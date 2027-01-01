package main

import (
	"bytes"
	"context"
	"crypto/subtle"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"strings"
	"time"
)

const (
	maxCount = 30
	maxTotal = 50
)

type rpcReq struct {
	JSONRPC string          `json:"jsonrpc"`
	ID      json.RawMessage `json:"id"`
	Method  string          `json:"method"`
	Params  json.RawMessage `json:"params"`
}

type pressStep struct {
	Key        string `json:"key"`
	Count      int    `json:"count"`
	IntervalMs int    `json:"interval_ms"`
	HoldMs     int    `json:"hold_ms"`
	WaitMs     int    `json:"wait_ms"`
}

type pressArgs struct {
	Key        string      `json:"key"`
	Count      int         `json:"count"`
	IntervalMs int         `json:"interval_ms"`
	HoldMs     int         `json:"hold_ms"`
	Sequence   []pressStep `json:"sequence"`
}

type remoteController interface {
	status() hidStatus
	sendKey(ctx context.Context, spec keySpec, holdMs int) error
}

type mcpServer struct {
	token           string
	q13wURL         string
	httpClient      *http.Client
	remote          remoteController
	audio           *audioReceiver
	sessionID       string
	powerDialogWait time.Duration
}

func newMCPServer(token, q13wURL string, q13wTimeout time.Duration, remote remoteController, audio *audioReceiver) *mcpServer {
	if q13wTimeout <= 0 {
		q13wTimeout = 1500 * time.Millisecond
	}
	return &mcpServer{
		token:           strings.TrimSpace(token),
		q13wURL:         strings.TrimSpace(q13wURL),
		httpClient:      &http.Client{Timeout: q13wTimeout},
		remote:          remote,
		audio:           audio,
		sessionID:       "q13w-mini3-" + intToStr(int(time.Now().UnixNano()&0x7fffffff)),
		powerDialogWait: 1000 * time.Millisecond,
	}
}

func clampInt(v, lo, hi, def int) int {
	if v == 0 {
		return def
	}
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func toolResult(id json.RawMessage, text string, isErr bool) map[string]any {
	return map[string]any{
		"jsonrpc": "2.0",
		"id":      id,
		"result": map[string]any{
			"content": []map[string]any{
				{"type": "text", "text": text},
			},
			"isError": isErr,
		},
	}
}

func (m *mcpServer) authorized(r *http.Request) bool {
	if m.token == "" {
		return true
	}
	auth := r.Header.Get("Authorization")
	if len(auth) < 7 || !strings.EqualFold(auth[:7], "Bearer ") {
		return false
	}
	got := strings.TrimSpace(auth[7:])
	return subtle.ConstantTimeCompare([]byte(got), []byte(m.token)) == 1
}

func (m *mcpServer) buildToolsList() []map[string]any {
	tools := make([]map[string]any, 0, 6)
	if m.q13wURL != "" {
		tools = append(tools,
			map[string]any{
				"name":        "open_tv_channel",
				"description": "Открыть один из 20 российских федеральных телеканалов на проекторе Q13W через Кинопоиск ТВ (либо эфир). Поддерживает названия, цифры 1-20 и словесные номера (первый канал, второй канал ... двадцатый канал).",
				"inputSchema": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"channel": map[string]any{
							"type":        "string",
							"description": "Название канала, номер 1-20 или словесный номер, например ТНТ, 2, второй канал, СТС, эфир.",
						},
					},
					"required": []string{"channel"},
				},
			},
			map[string]any{
				"name":        "open_app",
				"description": "Открыть приложение или системное меню на проекторе TouYinger Q13W.",
				"inputSchema": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"app": map[string]any{
							"type": "string",
							"enum": []string{
								"youtube", "kinopoisk", "tv", "vlc", "airscreen", "miracast",
								"hdmi", "bluetooth", "light", "light_system", "keystone", "home", "control",
							},
							"description": "Приложение или экран проектора.",
						},
					},
					"required": []string{"app"},
				},
			},
			map[string]any{
				"name":        "set_dual_audio",
				"description": "Настроить вывод звука проектора: режим (both, alice, projector), задержка I2S0 (0-250 мс), громкость проектора и Алисы, автовыбор профиля в Кинопоиске.",
				"inputSchema": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"mode": map[string]any{
							"type":        "string",
							"enum":        []string{"both", "alice", "projector"},
							"description": "Режим вывода звука: both (проектор + Алиса), alice (только Алиса), projector (только проектор).",
						},
						"enabled": map[string]any{
							"type":        "boolean",
							"description": "Включить (true = both) или выключить (false = projector) двойной звук.",
						},
						"delay_ms": map[string]any{
							"type":        "integer",
							"minimum":     0,
							"maximum":     250,
							"description": "Задержка динамиков проектора I2S0 в миллисекундах (0-250).",
						},
						"speaker_volume": map[string]any{
							"type":        "integer",
							"minimum":     0,
							"maximum":     100,
							"description": "Громкость встроенных динамиков проектора (0-100).",
						},
						"alice_volume": map[string]any{
							"type":        "integer",
							"minimum":     0,
							"maximum":     100,
							"description": "Громкость потока на Яндекс Станцию Мини 3 (0-100).",
						},
						"auto_profile": map[string]any{
							"type":        "boolean",
							"description": "Включить или выключить автовыбор профиля в Кинопоиске.",
						},
						"default_profile": map[string]any{
							"type":        "string",
							"description": "Имя профиля по умолчанию в Кинопоиске.",
						},
						"auto_return_after_cast": map[string]any{
							"type":        "boolean",
							"description": "Автоматически возвращаться к предыдущему приложению после окончания трансляции AirScreen или Miracast.",
						},
					},
				},
			},
			map[string]any{
				"name":        "set_volume",
				"description": "Управление общей громкостью активного вывода звука проектора Q13W.",
				"inputSchema": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"action": map[string]any{
							"type":        "string",
							"enum":        []string{"up", "down", "mute", "unmute", "set"},
							"description": "Действие с громкостью: up, down, mute, unmute или set.",
						},
						"level": map[string]any{
							"type":        "integer",
							"minimum":     0,
							"maximum":     100,
							"description": "Целевой уровень громкости (0-100), используется при action=set.",
						},
						"delta": map[string]any{
							"type":        "integer",
							"minimum":     1,
							"maximum":     100,
							"description": "Шаг изменения громкости для up/down (1-100, по умолчанию 5).",
						},
					},
					"required": []string{"action"},
				},
			},
			map[string]any{
				"name":        "set_light",
				"description": "Настроить яркость LED-лампы, яркость картинки (PQ), контраст, динамическую подсветку и HDR на проекторе Q13W. В тихом режиме (quiet) шум вентиляторов зафиксирован заводом, а яркость LED безопасно регулируется в пределах 1-30%.",
				"inputSchema": map[string]any{
					"type": "object",
					"properties": map[string]any{
						"brightness": map[string]any{
							"type":        "integer",
							"minimum":     1,
							"maximum":     100,
							"description": "Целевая яркость LED-лампы в % (1-30 в тихом режиме quiet, 1-100 в обычных режимах).",
						},
						"action": map[string]any{
							"type":        "string",
							"enum":        []string{"up", "down", "min", "max", "reset"},
							"description": "Быстрое действие с яркостью LED: up, down, min (1%), max (30% в quiet / 100% в обычном), reset.",
						},
						"delta": map[string]any{
							"type":        "integer",
							"minimum":     1,
							"maximum":     50,
							"description": "Шаг изменения яркости LED для up/down (1-50, по умолчанию 5).",
						},
						"pq_brightness": map[string]any{
							"type":        "integer",
							"minimum":     0,
							"maximum":     100,
							"description": "Яркость картинки PQ (0-100, сток 50).",
						},
						"contrast": map[string]any{
							"type":        "integer",
							"minimum":     0,
							"maximum":     100,
							"description": "Контраст картинки PQ (0-100, сток 50).",
						},
						"dynamic_bl": map[string]any{
							"type":        "boolean",
							"description": "Динамическая подсветка (недоступна в тихом режиме quiet).",
						},
						"hdr": map[string]any{
							"type":        "boolean",
							"description": "Включить или выключить HDR.",
						},
						"screen_dim": map[string]any{
							"type":        "integer",
							"minimum":     0,
							"maximum":     80,
							"description": "Программное затемнение экрана поверх LED-яркости в % (0-80, 0 = выкл).",
						},
					},
				},
			},
		)
	}
	if m.remote != nil {
		tools = append(tools, map[string]any{
			"name":        "press_remote",
			"description": "Нажать кнопку или серию кнопок на пульте TouYinger Q13W по Bluetooth Classic HID. Поддерживает key+count (до 30) или sequence (до 50 нажатий суммарно).",
			"inputSchema": map[string]any{
				"type": "object",
				"properties": map[string]any{
					"key": map[string]any{
						"type":        "string",
						"description": "Кнопка пульта Q13W: up, down, left, right, ok, enter, back, home, menu, settings, source, bluetooth, focus_plus, focus_minus, vol_up, vol_down, mute, power, play, pause, stop, next, prev, rewind, fast_forward, space, backspace, tab, escape, 0-9 (или русский алиас).",
					},
					"count": map[string]any{
						"type":        "integer",
						"minimum":     1,
						"maximum":     maxCount,
						"description": "Сколько раз подряд нажать кнопку key (по умолчанию 1, до 30).",
					},
					"interval_ms": map[string]any{
						"type":        "integer",
						"minimum":     60,
						"maximum":     1000,
						"description": "Пауза между повторными нажатиями в мс (по умолчанию 140).",
					},
					"hold_ms": map[string]any{
						"type":        "integer",
						"minimum":     30,
						"maximum":     2000,
						"description": "Длительность удержания кнопки в мс (по умолчанию 55).",
					},
					"sequence": map[string]any{
						"type":        "array",
						"description": "Последовательность шагов для составной команды, например вправо 4 раза и нажать ок.",
						"items": map[string]any{
							"type": "object",
							"properties": map[string]any{
								"key":         map[string]any{"type": "string", "description": "Кнопка пульта Q13W."},
								"count":       map[string]any{"type": "integer", "minimum": 1, "maximum": maxCount, "description": "Число нажатий."},
								"interval_ms": map[string]any{"type": "integer", "minimum": 60, "maximum": 1000, "description": "Пауза между нажатиями в мс."},
								"hold_ms":     map[string]any{"type": "integer", "minimum": 30, "maximum": 2000, "description": "Удержание кнопки в мс."},
								"wait_ms":     map[string]any{"type": "integer", "minimum": 0, "maximum": 5000, "description": "Пауза после шага в мс."},
							},
							"required": []string{"key"},
						},
					},
				},
			},
		})
	}
	if m.q13wURL != "" && m.remote != nil {
		tools = append(tools, map[string]any{
			"name":        "power_off",
			"description": "Безопасно выключить проектор TouYinger Q13W: сначала проверяет, что проектор онлайн, затем нажимает кнопку питания и подтверждает выключение.",
			"inputSchema": map[string]any{"type": "object", "properties": map[string]any{}},
		})
	}
	tools = append(tools, map[string]any{
		"name":        "get_status",
		"description": "Получить объединённое состояние проектора Q13W, приёмника звука audio_rx и Bluetooth HID пульта.",
		"inputSchema": map[string]any{"type": "object", "properties": map[string]any{}},
	})
	return tools
}

func (m *mcpServer) healthURL() string {
	if m.q13wURL == "" {
		return ""
	}
	if strings.HasSuffix(m.q13wURL, "/mcp") {
		return strings.TrimSuffix(m.q13wURL, "/mcp") + "/health"
	}
	return m.q13wURL + "/health"
}

func (m *mcpServer) isProjectorOnline(ctx context.Context) bool {
	u := m.healthURL()
	if u == "" {
		return false
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return false
	}
	resp, err := m.httpClient.Do(req)
	if err != nil {
		return false
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
	return resp.StatusCode >= 200 && resp.StatusCode < 300
}

func (m *mcpServer) handlePowerOff(ctx context.Context) (string, bool) {
	if m.q13wURL == "" || m.remote == nil {
		return "Безопасное выключение проектора не настроено.", true
	}
	if !m.isProjectorOnline(ctx) {
		log.Printf("power_off: projector offline, skipping")
		return "Проектор уже выключен.", false
	}
	powerSpec, _ := resolveKey("power")
	okSpec, _ := resolveKey("ok")
	log.Printf("power_off: projector online, sending power")
	if err := m.remote.sendKey(ctx, powerSpec, 60); err != nil {
		log.Printf("power_off: power send failed: %v", err)
		return "Проектор включён, но Bluetooth-пульт не смог подключиться. Повтори команду через пару секунд.", true
	}
	wait := m.powerDialogWait
	if wait <= 0 {
		wait = 1000 * time.Millisecond
	}
	select {
	case <-ctx.Done():
		log.Printf("power_off: aborted before ok")
		return "Операция прервана по таймауту.", true
	case <-time.After(wait):
	}
	log.Printf("power_off: sending ok")
	if err := m.remote.sendKey(ctx, okSpec, 55); err != nil {
		if ctx.Err() == nil {
			log.Printf("power_off: ok send failed (%v), retrying once", err)
			select {
			case <-ctx.Done():
				return "Операция прервана по таймауту.", true
			case <-time.After(300 * time.Millisecond):
			}
			if err2 := m.remote.sendKey(ctx, okSpec, 55); err2 == nil {
				log.Printf("power_off: done (retry)")
				return "Выключаю проектор.", false
			} else {
				err = err2
			}
		}
		log.Printf("power_off: ok send failed: %v", err)
		return "Кнопка питания нажата, но не удалось подтвердить выключение проектора.", true
	}
	log.Printf("power_off: done")
	return "Выключаю проектор.", false
}

func (m *mcpServer) proxyToolCall(ctx context.Context, name string, args json.RawMessage) (string, bool) {
	if m.q13wURL == "" {
		return "Проектор Q13W не настроен в q13w-mini3.", true
	}
	if len(args) == 0 {
		args = json.RawMessage(`{}`)
	}
	payload, err := json.Marshal(map[string]any{
		"jsonrpc": "2.0",
		"id":      1,
		"method":  "tools/call",
		"params": map[string]any{
			"name":      name,
			"arguments": json.RawMessage(args),
		},
	})
	if err != nil {
		return "Не удалось подготовить запрос к проектору.", true
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, m.q13wURL, bytes.NewReader(payload))
	if err != nil {
		return "Проектор Q13W сейчас выключен или не отвечает по сети.", true
	}
	req.Header.Set("Content-Type", "application/json")
	if m.token != "" {
		req.Header.Set("Authorization", "Bearer "+m.token)
	}

	resp, err := m.httpClient.Do(req)
	if err != nil {
		return "Проектор Q13W сейчас выключен или не отвечает по сети.", true
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusUnauthorized {
		return "Ошибка авторизации на проекторе Q13W (проверь Q13W_MCP_TOKEN).", true
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "Проектор Q13W вернул ошибку при обработке команды.", true
	}

	body, err := io.ReadAll(io.LimitReader(resp.Body, 256*1024))
	if err != nil {
		return "Проектор Q13W сейчас выключен или не отвечает по сети.", true
	}
	var rpcResp struct {
		Result struct {
			Content []struct {
				Type string `json:"type"`
				Text string `json:"text"`
			} `json:"content"`
			IsError bool `json:"isError"`
		} `json:"result"`
		Error *struct {
			Message string `json:"message"`
		} `json:"error"`
	}
	if err := json.Unmarshal(body, &rpcResp); err != nil {
		return "Проектор Q13W вернул некорректный ответ.", true
	}
	if rpcResp.Error != nil {
		return "Ошибка команды на проекторе Q13W.", true
	}
	for _, c := range rpcResp.Result.Content {
		if c.Type == "text" {
			return c.Text, rpcResp.Result.IsError
		}
	}
	return "Команда выполнена.", rpcResp.Result.IsError
}

func (m *mcpServer) combinedStatus(ctx context.Context) string {
	out := map[string]any{
		"projector_online": false,
	}
	if m.q13wURL != "" {
		txt, isErr := m.proxyToolCall(ctx, "get_status", json.RawMessage(`{}`))
		if !isErr {
			var proj map[string]any
			if err := json.Unmarshal([]byte(txt), &proj); err == nil {
				for k, v := range proj {
					out[k] = v
				}
				out["projector_online"] = true
			}
		}
	}
	if m.remote != nil {
		st := m.remote.status()
		out["remote"] = map[string]any{
			"enabled":        st.Enabled,
			"connected":      st.Connected,
			"ctrl_connected": st.CtrlConnected,
			"intr_connected": st.IntrConnected,
			"registered":     st.Registered,
			"transport":      st.Transport,
			"last_key":       st.LastKey,
		}
	} else {
		out["remote"] = map[string]any{"enabled": false}
	}
	if m.audio != nil {
		out["audio_rx"] = m.audio.status()
	} else {
		out["audio_rx"] = map[string]any{"enabled": false}
	}
	b, _ := json.Marshal(out)
	return string(b)
}

func (m *mcpServer) handlePressRemote(ctx context.Context, rawArgs json.RawMessage) (string, bool) {
	if m.remote == nil {
		return "Bluetooth HID пульт отключён в q13w-mini3.", true
	}
	var args pressArgs
	if err := json.Unmarshal(rawArgs, &args); err != nil {
		return "неверные параметры press_remote", true
	}
	steps := args.Sequence
	if len(steps) == 0 && strings.TrimSpace(args.Key) != "" {
		steps = []pressStep{{
			Key:        args.Key,
			Count:      args.Count,
			IntervalMs: args.IntervalMs,
			HoldMs:     args.HoldMs,
		}}
	}
	if len(steps) == 0 {
		return "не указана кнопка", true
	}

	total := 0
	specs := make([]keySpec, len(steps))
	for i := range steps {
		spec, ok := resolveKey(steps[i].Key)
		if !ok {
			return "неизвестная кнопка: " + steps[i].Key, true
		}
		specs[i] = spec
		steps[i].Key = spec.Name
		steps[i].Count = clampInt(steps[i].Count, 1, maxCount, 1)
		steps[i].IntervalMs = clampInt(steps[i].IntervalMs, 60, 1000, 140)
		steps[i].HoldMs = clampInt(steps[i].HoldMs, 30, 2000, 55)
		if steps[i].WaitMs < 0 {
			steps[i].WaitMs = 0
		}
		if steps[i].WaitMs > 5000 {
			steps[i].WaitMs = 5000
		}
		total += steps[i].Count
	}
	if total > maxTotal {
		return fmt.Sprintf("слишком много нажатий (%d, лимит %d)", total, maxTotal), true
	}

	parts := make([]string, 0, len(steps))
	for si, st := range steps {
		spec := specs[si]
		for ci := 0; ci < st.Count; ci++ {
			if err := ctx.Err(); err != nil {
				return "Операция прервана по таймауту.", true
			}
			if err := m.remote.sendKey(ctx, spec, st.HoldMs); err != nil {
				return "Пульт не подключён к проектору (возможно, проектор выключен).", true
			}
			if ci < st.Count-1 {
				select {
				case <-ctx.Done():
					return "Операция прервана по таймауту.", true
				case <-time.After(time.Duration(st.IntervalMs) * time.Millisecond):
				}
			}
		}
		wait := st.WaitMs
		if wait == 0 && si < len(steps)-1 {
			wait = st.IntervalMs
		}
		if wait > 0 {
			select {
			case <-ctx.Done():
				return "Операция прервана по таймауту.", true
			case <-time.After(time.Duration(wait) * time.Millisecond):
			}
		}
		if st.Count > 1 {
			parts = append(parts, fmt.Sprintf("%s×%d", spec.Name, st.Count))
		} else {
			parts = append(parts, spec.Name)
		}
	}
	return "Нажал: " + strings.Join(parts, ", "), false
}

func (m *mcpServer) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if !m.authorized(r) {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "unauthorized"})
		return
	}
	if r.Method == http.MethodDelete {
		w.WriteHeader(http.StatusOK)
		return
	}
	if r.Method != http.MethodPost {
		w.WriteHeader(http.StatusMethodNotAllowed)
		return
	}
	body, err := io.ReadAll(io.LimitReader(r.Body, 256*1024))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "read body failed"})
		return
	}
	var req rpcReq
	if err := json.Unmarshal(body, &req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid json"})
		return
	}
	if len(req.ID) == 0 || strings.HasPrefix(req.Method, "notifications/") {
		w.WriteHeader(http.StatusAccepted)
		return
	}

	w.Header().Set("Mcp-Session-Id", m.sessionID)

	switch req.Method {
	case "initialize":
		var initParams struct {
			ProtocolVersion string `json:"protocolVersion"`
		}
		_ = json.Unmarshal(req.Params, &initParams)
		pv := initParams.ProtocolVersion
		if pv == "" {
			pv = "2025-03-26"
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"jsonrpc": "2.0",
			"id":      req.ID,
			"result": map[string]any{
				"protocolVersion": pv,
				"capabilities":    map[string]any{"tools": map[string]any{"listChanged": false}},
				"serverInfo": map[string]any{
					"name":    "q13w-mini3",
					"version": serviceVersion,
				},
			},
		})

	case "ping":
		writeJSON(w, http.StatusOK, map[string]any{"jsonrpc": "2.0", "id": req.ID, "result": map[string]any{}})

	case "tools/list":
		writeJSON(w, http.StatusOK, map[string]any{
			"jsonrpc": "2.0",
			"id":      req.ID,
			"result":  map[string]any{"tools": m.buildToolsList()},
		})

	case "tools/call":
		var call struct {
			Name      string          `json:"name"`
			Arguments json.RawMessage `json:"arguments"`
		}
		if err := json.Unmarshal(req.Params, &call); err != nil {
			writeJSON(w, http.StatusOK, toolResult(req.ID, "invalid params", true))
			return
		}
		switch call.Name {
		case "press_remote":
			txt, isErr := m.handlePressRemote(r.Context(), call.Arguments)
			writeJSON(w, http.StatusOK, toolResult(req.ID, txt, isErr))
		case "power_off":
			txt, isErr := m.handlePowerOff(r.Context())
			writeJSON(w, http.StatusOK, toolResult(req.ID, txt, isErr))
		case "remote_status":
			if m.remote == nil {
				writeJSON(w, http.StatusOK, toolResult(req.ID, `{"enabled":false}`, false))
				return
			}
			st := m.remote.status()
			b, _ := json.Marshal(map[string]any{
				"enabled":        st.Enabled,
				"connected":      st.Connected,
				"ctrl_connected": st.CtrlConnected,
				"intr_connected": st.IntrConnected,
				"registered":     st.Registered,
				"transport":      st.Transport,
				"last_key":       st.LastKey,
				"supported_keys": supportedKeyNames(),
			})
			writeJSON(w, http.StatusOK, toolResult(req.ID, string(b), false))
		case "get_status":
			writeJSON(w, http.StatusOK, toolResult(req.ID, m.combinedStatus(r.Context()), false))
		case "open_tv_channel", "open_app", "set_dual_audio", "set_volume", "set_light":
			txt, isErr := m.proxyToolCall(r.Context(), call.Name, call.Arguments)
			writeJSON(w, http.StatusOK, toolResult(req.ID, txt, isErr))
		default:
			writeJSON(w, http.StatusOK, toolResult(req.ID, "unknown tool: "+call.Name, true))
		}

	default:
		writeJSON(w, http.StatusOK, map[string]any{
			"jsonrpc": "2.0",
			"id":      req.ID,
			"error":   map[string]any{"code": -32601, "message": "method not found"},
		})
	}
}
