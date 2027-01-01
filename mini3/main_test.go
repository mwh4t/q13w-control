package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/binary"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

type fakeRemote struct {
	connected bool
	lastKey   string
	keys      []string
	err       error
}

func (f *fakeRemote) status() hidStatus {
	return hidStatus{
		Enabled:       true,
		Connected:     f.connected,
		CtrlConnected: f.connected,
		IntrConnected: f.connected,
		Registered:    true,
		Transport:     "classic_hid",
		LastKey:       f.lastKey,
	}
}

func (f *fakeRemote) sendKey(_ context.Context, spec keySpec, _ int) error {
	if f.err != nil {
		return f.err
	}
	f.lastKey = spec.Name
	f.keys = append(f.keys, spec.Name)
	return nil
}

func TestKeymapCoverage(t *testing.T) {
	required := []string{
		"up", "down", "left", "right", "ok", "enter", "back", "home", "menu",
		"settings", "source", "bluetooth", "focus_minus", "focus_plus",
		"vol_up", "vol_down", "mute", "power",
		"play", "pause", "stop", "next", "prev", "rewind", "fast_forward",
	}
	for _, k := range required {
		if _, ok := resolveKey(k); !ok {
			t.Fatalf("missing canonical key %q", k)
		}
	}
	aliases := map[string]string{
		"вправо":           "right",
		"выбор":            "ok",
		"шестеренку":       "settings",
		"настройка":        "settings",
		"фокус плюс":       "focus_plus",
		"фокус-":           "focus_minus",
		"блютус":           "bluetooth",
		"без звука":        "mute",
		"перемотка вперёд": "fast_forward",
	}
	for raw, want := range aliases {
		got, ok := resolveKey(raw)
		if !ok || got.Name != want {
			t.Fatalf("alias %q -> got (%v, %q), want %q", raw, ok, got.Name, want)
		}
	}
}

func TestAudioHeaderSeqAndScale(t *testing.T) {
	token := "test-token-123"
	sum := sha256.Sum256([]byte(token))
	tag := sum[:4]

	pkt := make([]byte, audioHeaderSize+8)
	copy(pkt[:4], audioMagic)
	copy(pkt[4:8], tag)
	binary.BigEndian.PutUint32(pkt[8:12], 50000)
	binary.BigEndian.PutUint16(pkt[12:14], 50)
	binary.BigEndian.PutUint16(pkt[14:16], audioFlagStart)

	seq, gain, flags, payload, ok := parseAudioPacket(pkt, tag)
	if !ok || seq != 50000 || gain != 50 || flags != audioFlagStart || len(payload) != 8 {
		t.Fatalf("parse valid packet failed: ok=%v seq=%d gain=%d flags=%d len=%d", ok, seq, gain, flags, len(payload))
	}

	pktBad := append([]byte(nil), pkt...)
	pktBad[4] ^= 0xff
	if _, _, _, _, ok := parseAudioPacket(pktBad, tag); ok {
		t.Fatal("bad auth tag should be rejected")
	}

	var st audioSeqState
	if !st.accept(50000, audioFlagStart) {
		t.Fatal("first packet rejected")
	}
	if st.accept(49995, 0) {
		t.Fatal("recent out-of-order packet should be rejected")
	}
	// apk restart resets seq from 50000 back to 2 (outside 200-packet window)
	if !st.accept(2, audioFlagStart) {
		t.Fatal("restarted apk seq=2 should be accepted")
	}

	src := make([]byte, 4)
	dst := make([]byte, 4)
	negSample := int16(-20000)
	binary.LittleEndian.PutUint16(src[0:2], uint16(int16(20000)))
	binary.LittleEndian.PutUint16(src[2:4], uint16(negSample))
	scalePCM(dst, src, 50)
	got0 := int16(binary.LittleEndian.Uint16(dst[0:2]))
	got1 := int16(binary.LittleEndian.Uint16(dst[2:4]))
	if got0 != 5000 || got1 != -5000 {
		t.Fatalf("scalePCM 50%% = (%d, %d), want (5000, -5000)", got0, got1)
	}
	scalePCM(dst, src, 0)
	if !bytes.Equal(dst, []byte{0, 0, 0, 0}) {
		t.Fatalf("scalePCM 0%% not zeroed: %v", dst)
	}
}

func TestMCPFacade(t *testing.T) {
	mockProj := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/health" {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{"ok":true}`))
			return
		}
		if r.Header.Get("Authorization") != "Bearer secret" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		var req struct {
			Params struct {
				Name string `json:"name"`
			} `json:"params"`
		}
		_ = json.NewDecoder(r.Body).Decode(&req)
		text := "ok from projector"
		if req.Params.Name == "get_status" {
			text = `{"audio_mode":"both","capture_active":true,"actual_i2s0_delay_ms":75}`
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"jsonrpc": "2.0",
			"id":      1,
			"result": map[string]any{
				"content": []map[string]any{{"type": "text", "text": text}},
				"isError": false,
			},
		})
	}))
	defer mockProj.Close()

	rem := &fakeRemote{connected: true}
	aud := newAudioReceiver(audioConfig{Enabled: false})
	srv := newMCPServer("secret", mockProj.URL+"/mcp", 500*time.Millisecond, rem, aud)
	srv.powerDialogWait = 10 * time.Millisecond

	call := func(auth, body string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodPost, "/mcp", strings.NewReader(body))
		if auth != "" {
			req.Header.Set("Authorization", auth)
		}
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, req)
		return rec
	}

	// auth check
	if rec := call("", `{"jsonrpc":"2.0","id":1,"method":"ping"}`); rec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 without token, got %d", rec.Code)
	}

	// initialize echoes protocol version
	rec := call("Bearer secret", `{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}`)
	if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), `"2024-11-05"`) {
		t.Fatalf("initialize failed: %d %s", rec.Code, rec.Body.String())
	}

	// tools/list returns all 8 tools instantaneously
	rec = call("Bearer secret", `{"jsonrpc":"2.0","id":2,"method":"tools/list"}`)
	if rec.Code != http.StatusOK {
		t.Fatalf("tools/list failed: %d", rec.Code)
	}
	for _, tool := range []string{"open_tv_channel", "open_app", "set_dual_audio", "set_volume", "set_light", "press_remote", "power_off", "get_status"} {
		if !strings.Contains(rec.Body.String(), `"`+tool+`"`) {
			t.Fatalf("missing tool %q in tools/list", tool)
		}
	}
	if !strings.Contains(rec.Body.String(), `"screen_dim"`) {
		t.Fatalf("missing screen_dim in set_light schema: %s", rec.Body.String())
	}
	if !strings.Contains(rec.Body.String(), `"miracast"`) {
		t.Fatalf("missing miracast in open_app enum: %s", rec.Body.String())
	}
	if !strings.Contains(rec.Body.String(), `"auto_return_after_cast"`) {
		t.Fatalf("missing auto_return_after_cast in set_dual_audio schema: %s", rec.Body.String())
	}

	// set_light proxies to projector mcp including screen_dim
	rec = call("Bearer secret", `{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"set_light","arguments":{"brightness":10,"screen_dim":25}}}`)
	if rec.Code != http.StatusOK || !strings.Contains(rec.Body.String(), "ok from projector") {
		t.Fatalf("set_light proxy failed: %d %s", rec.Code, rec.Body.String())
	}

	// power_off when projector is online sends power then ok
	rem.keys = nil
	rec = call("Bearer secret", `{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"power_off","arguments":{}}}`)
	if !strings.Contains(rec.Body.String(), "Выключаю проектор.") || strings.Join(rem.keys, ",") != "power,ok" {
		t.Fatalf("power_off online failed: %s keys=%v", rec.Body.String(), rem.keys)
	}
	rem.keys = nil

	// combined get_status online
	rec = call("Bearer secret", `{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_status","arguments":{}}}`)
	if !strings.Contains(rec.Body.String(), `\"projector_online\":true`) || !strings.Contains(rec.Body.String(), `\"audio_rx\"`) {
		t.Fatalf("get_status online failed: %s", rec.Body.String())
	}

	// press_remote sequence
	rec = call("Bearer secret", `{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"press_remote","arguments":{"sequence":[{"key":"вправо","count":2,"interval_ms":60,"hold_ms":30},{"key":"ок","hold_ms":30}]}}}`)
	if !strings.Contains(rec.Body.String(), `right×2, ok`) || len(rem.keys) != 3 {
		t.Fatalf("press_remote sequence failed: %s keys=%v", rec.Body.String(), rem.keys)
	}

	// offline projector handling: no raw IP or Go error
	srvOff := newMCPServer("secret", "http://127.0.0.1:1/mcp", 200*time.Millisecond, rem, aud)
	req := httptest.NewRequest(http.MethodPost, "/mcp", strings.NewReader(`{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"open_app","arguments":{"app":"youtube"}}}`))
	req.Header.Set("Authorization", "Bearer secret")
	rec = httptest.NewRecorder()
	srvOff.ServeHTTP(rec, req)
	if !strings.Contains(rec.Body.String(), "выключен или не отвечает по сети") || strings.Contains(rec.Body.String(), "127.0.0.1") {
		t.Fatalf("offline error message leak or wrong text: %s", rec.Body.String())
	}
	req = httptest.NewRequest(http.MethodPost, "/mcp", strings.NewReader(`{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"get_status","arguments":{}}}`))
	req.Header.Set("Authorization", "Bearer secret")
	rec = httptest.NewRecorder()
	srvOff.ServeHTTP(rec, req)
	if !strings.Contains(rec.Body.String(), `\"projector_online\":false`) || !strings.Contains(rec.Body.String(), `"isError":false`) {
		t.Fatalf("offline get_status should succeed with projector_online=false: %s", rec.Body.String())
	}

	// offline power_off must not press any button
	rem.keys = nil
	req = httptest.NewRequest(http.MethodPost, "/mcp", strings.NewReader(`{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{"name":"power_off","arguments":{}}}`))
	req.Header.Set("Authorization", "Bearer secret")
	rec = httptest.NewRecorder()
	srvOff.ServeHTTP(rec, req)
	if !strings.Contains(rec.Body.String(), "Проектор уже выключен.") || len(rem.keys) != 0 {
		t.Fatalf("offline power_off failed: %s keys=%v", rec.Body.String(), rem.keys)
	}
	if !strings.Contains(rec.Body.String(), `"isError":false`) {
		t.Fatalf("offline power_off should return isError=false: %s", rec.Body.String())
	}

	// online power_off when remote fails must report projector is on
	remErr := &fakeRemote{connected: false, err: context.DeadlineExceeded}
	srvErr := newMCPServer("secret", mockProj.URL+"/mcp", 500*time.Millisecond, remErr, aud)
	srvErr.powerDialogWait = 10 * time.Millisecond
	req = httptest.NewRequest(http.MethodPost, "/mcp", strings.NewReader(`{"jsonrpc":"2.0","id":9,"method":"tools/call","params":{"name":"power_off","arguments":{}}}`))
	req.Header.Set("Authorization", "Bearer secret")
	rec = httptest.NewRecorder()
	srvErr.ServeHTTP(rec, req)
	if !strings.Contains(rec.Body.String(), `"isError":true`) ||
		!strings.Contains(rec.Body.String(), "Проектор включён") ||
		strings.Contains(rec.Body.String(), "уже выключен") ||
		strings.Contains(rec.Body.String(), "возможно, проектор выключен") {
		t.Fatalf("online power_off remote error message wrong: %s", rec.Body.String())
	}
}
