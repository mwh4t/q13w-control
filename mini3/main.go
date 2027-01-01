package main

import (
	"context"
	"flag"
	"log"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"
)

const serviceVersion = "2.3.0"

func envStr(key, def string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return def
}

func envInt(key string, def int) int {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		if n, err := strconv.Atoi(v); err == nil && n > 0 {
			return n
		}
	}
	return def
}

func envBool(key string, def bool) bool {
	v := strings.ToLower(strings.TrimSpace(os.Getenv(key)))
	switch v {
	case "1", "true", "yes", "on":
		return true
	case "0", "false", "no", "off":
		return false
	default:
		return def
	}
}

func main() {
	defListen := envStr("Q13W_MCP_LISTEN", "127.0.0.1:8766")
	defQ13wURL := envStr("Q13W_URL", "")
	defQ13wTimeout := envInt("Q13W_TIMEOUT_MS", 1500)
	defAudioEnabled := envBool("Q13W_AUDIO_ENABLED", true)
	defAudioListen := envStr("Q13W_AUDIO_LISTEN", ":48001")
	defPeer := envStr("Q13W_BT_MAC", "")
	defBlockMAC := envStr("Q13W_BLOCK_A2DP_MAC", "")
	defRemoteEnabled := envBool("Q13W_REMOTE_ENABLED", defPeer != "")

	listenAddr := flag.String("listen", defListen, "mcp http listen address")
	q13wURL := flag.String("q13w-url", defQ13wURL, "projector mcp endpoint url")
	q13wTimeoutMs := flag.Int("q13w-timeout-ms", defQ13wTimeout, "projector mcp request timeout in ms")
	audioEnabled := flag.Bool("audio", defAudioEnabled, "enable udp pcm receiver")
	audioListen := flag.String("audio-listen", defAudioListen, "udp pcm listen address")
	remoteEnabled := flag.Bool("remote", defRemoteEnabled, "enable bluetooth classic hid remote")
	peerMAC := flag.String("peer", defPeer, "bonded projector mac for proactive reconnect")
	blockA2dpMAC := flag.String("block-a2dp-mac", defBlockMAC, "projector mac whose audio profiles are rejected")
	flag.Parse()

	token := strings.TrimSpace(os.Getenv("Q13W_MCP_TOKEN"))

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	audio := newAudioReceiver(audioConfig{
		Enabled:       *audioEnabled,
		ListenAddr:    *audioListen,
		Device:        envStr("Q13W_AUDIO_DEVICE", "speakers"),
		BufferUS:      envInt("Q13W_AUDIO_BUFFER_US", 100000),
		PeriodUS:      envInt("Q13W_AUDIO_PERIOD_US", 20000),
		PrebufPackets: envInt("Q13W_AUDIO_PREBUF", 6),
		IdleTimeout:   time.Duration(envInt("Q13W_AUDIO_IDLE_MS", 3000)) * time.Millisecond,
		Token:         token,
	})
	if err := audio.start(ctx); err != nil {
		log.Printf("audio start error (continuing without audio): %v", err)
	}
	defer audio.stop()

	var remote *hidServer
	var remoteIface remoteController
	if *remoteEnabled {
		blockMAC := strings.TrimSpace(*blockA2dpMAC)
		if blockMAC == "" {
			blockMAC = strings.TrimSpace(*peerMAC)
		}
		h, err := newHIDServer(*peerMAC, blockMAC)
		if err != nil {
			log.Printf("hid init error (continuing without remote): %v", err)
		} else if err := h.start(); err != nil {
			log.Printf("hid start error (continuing without remote): %v", err)
		} else {
			remote = h
			remoteIface = h
			defer remote.close()
		}
	} else {
		log.Printf("hid: disabled")
	}

	mcp := newMCPServer(token, *q13wURL, time.Duration(*q13wTimeoutMs)*time.Millisecond, remoteIface, audio)

	mux := http.NewServeMux()
	mux.HandleFunc("/health", func(w http.ResponseWriter, _ *http.Request) {
		var rStat any = map[string]any{"enabled": false}
		if remote != nil {
			rStat = remote.status()
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":               true,
			"service":          "q13w-mini3",
			"version":          serviceVersion,
			"proxy_configured": strings.TrimSpace(*q13wURL) != "",
			"audio_rx":         audio.status(),
			"remote":           rStat,
		})
	})
	mux.Handle("/mcp", mcp)

	srv := &http.Server{
		Addr:    *listenAddr,
		Handler: mux,
	}

	go func() {
		log.Printf("q13w-mini3 %s listening on %s (proxy=%v audio=%v remote=%v)",
			serviceVersion, *listenAddr, strings.TrimSpace(*q13wURL) != "", audio.enabled, remote != nil)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("http server: %v", err)
		}
	}()

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	log.Printf("shutting down q13w-mini3")
	cancel()

	shutCtx, shutCancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer shutCancel()
	_ = srv.Shutdown(shutCtx)
}
