package main

import (
	"crypto/sha256"
	"crypto/subtle"
	"encoding/binary"
	"io"
	"log"
	"net"
	"os"
	"os/exec"
	"os/signal"
	"strconv"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

const (
	magic      = "Q13A"
	headerSize = 16
	flagStop   = 1
	flagStart  = 2
)

func envStr(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}

func envInt(key string, def int) int {
	if v := os.Getenv(key); v != "" {
		if n, err := strconv.Atoi(v); err == nil && n > 0 {
			return n
		}
	}
	return def
}

func scalePCM(dst, src []byte, gainPct uint16) {
	if gainPct >= 100 {
		copy(dst, src)
		return
	}
	if gainPct == 0 {
		clear(dst)
		return
	}
	// quadratic perceptual volume curve
	g := float64(gainPct) / 100.0
	mult := g * g
	for i := 0; i+1 < len(src); i += 2 {
		s := int16(binary.LittleEndian.Uint16(src[i : i+2]))
		v := int(float64(s) * mult)
		if v > 32767 {
			v = 32767
		} else if v < -32768 {
			v = -32768
		}
		binary.LittleEndian.PutUint16(dst[i:i+2], uint16(int16(v)))
	}
}

type player struct {
	mu       sync.Mutex
	device   string
	bufferUS int
	periodUS int
	cmd      *exec.Cmd
	stdin    io.WriteCloser
	prebuf   [][]byte
}

func (p *player) hasPendingOrOpen() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.stdin != nil || len(p.prebuf) > 0
}

func (p *player) openLocked() error {
	args := []string{
		"-q",
		"-D", p.device,
		"-t", "raw",
		"-f", "S16_LE",
		"-c", "2",
		"-r", "48000",
		"-B", strconv.Itoa(p.bufferUS),
		"-F", strconv.Itoa(p.periodUS),
	}
	cmd := exec.Command("/usr/bin/aplay", args...)
	cmd.Stderr = os.Stderr
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return err
	}
	if err := cmd.Start(); err != nil {
		_ = stdin.Close()
		return err
	}
	p.cmd = cmd
	p.stdin = stdin
	log.Printf("aplay started (pid=%d device=%s buf=%dus)", cmd.Process.Pid, p.device, p.bufferUS)
	for _, chunk := range p.prebuf {
		if _, err := p.stdin.Write(chunk); err != nil {
			p.closeLocked("write prebuf failed")
			return err
		}
	}
	p.prebuf = p.prebuf[:0]
	return nil
}

func (p *player) write(pcm []byte, prebufPackets int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.stdin == nil {
		cp := make([]byte, len(pcm))
		copy(cp, pcm)
		p.prebuf = append(p.prebuf, cp)
		if len(p.prebuf) >= prebufPackets {
			if err := p.openLocked(); err != nil {
				log.Printf("aplay open error: %v", err)
				p.prebuf = p.prebuf[:0]
			}
		}
		return
	}
	if _, err := p.stdin.Write(pcm); err != nil {
		log.Printf("aplay write error: %v", err)
		p.closeLocked("write error")
	}
}

func (p *player) close(reason string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.closeLocked(reason)
}

func (p *player) closeLocked(reason string) {
	p.prebuf = p.prebuf[:0]
	if p.stdin != nil {
		_ = p.stdin.Close()
		p.stdin = nil
	}
	if p.cmd != nil {
		cmd := p.cmd
		p.cmd = nil
		done := make(chan struct{})
		go func() {
			_ = cmd.Wait()
			close(done)
		}()
		select {
		case <-done:
		case <-time.After(1 * time.Second):
			if cmd.Process != nil {
				_ = cmd.Process.Kill()
			}
			<-done
		}
		log.Printf("aplay stopped (%s)", reason)
	}
}

func main() {
	token := os.Getenv("Q13W_MCP_TOKEN")
	if token == "" {
		log.Fatal("Q13W_MCP_TOKEN is required")
	}
	sum := sha256.Sum256([]byte(token))
	authTag := sum[:4]

	listen := envStr("Q13W_AUDIO_LISTEN", ":48001")
	idle := time.Duration(envInt("Q13W_AUDIO_IDLE_MS", 3000)) * time.Millisecond
	prebufPackets := envInt("Q13W_AUDIO_PREBUF", 5)

	pl := &player{
		device:   envStr("Q13W_AUDIO_DEVICE", "speakers"),
		bufferUS: envInt("Q13W_AUDIO_BUFFER_US", 80000),
		periodUS: envInt("Q13W_AUDIO_PERIOD_US", 20000),
	}

	addr, err := net.ResolveUDPAddr("udp", listen)
	if err != nil {
		log.Fatalf("resolve udp: %v", err)
	}
	conn, err := net.ListenUDP("udp", addr)
	if err != nil {
		log.Fatalf("listen udp: %v", err)
	}
	_ = conn.SetReadBuffer(131072)

	var shuttingDown atomic.Bool
	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)
	go func() {
		<-sigCh
		shuttingDown.Store(true)
		_ = conn.Close()
	}()

	log.Printf("q13w-audio-rx listening on %s (device=%s buf=%dus period=%dus idle=%s)",
		listen, pl.device, pl.bufferUS, pl.periodUS, idle)

	buf := make([]byte, 8192)
	scaled := make([]byte, 8192)
	var lastSeq uint32
	hasSeq := false
	var lastValidPkt time.Time

	for {
		if pl.hasPendingOrOpen() {
			if !lastValidPkt.IsZero() {
				deadline := lastValidPkt.Add(idle)
				if !time.Now().Before(deadline) {
					pl.close("idle")
					hasSeq = false
					lastValidPkt = time.Time{}
					continue
				}
				_ = conn.SetReadDeadline(deadline)
			} else {
				_ = conn.SetReadDeadline(time.Now().Add(idle))
			}
		} else {
			_ = conn.SetReadDeadline(time.Time{})
		}
		n, _, err := conn.ReadFromUDP(buf)
		if err != nil {
			if shuttingDown.Load() {
				break
			}
			if ne, ok := err.(net.Error); ok && ne.Timeout() {
				pl.close("idle")
				hasSeq = false
				lastValidPkt = time.Time{}
				continue
			}
			continue
		}
		if n < headerSize || string(buf[:4]) != magic {
			continue
		}
		if subtle.ConstantTimeCompare(buf[4:8], authTag) != 1 {
			continue
		}
		seq := binary.BigEndian.Uint32(buf[8:12])
		gain := binary.BigEndian.Uint16(buf[12:14])
		flags := binary.BigEndian.Uint16(buf[14:16])

		if flags&flagStop != 0 {
			pl.close("stop flag")
			hasSeq = false
			lastValidPkt = time.Time{}
			continue
		}
		payload := buf[headerSize:n]
		if len(payload) == 0 || len(payload)%4 != 0 {
			continue
		}
		diff := int32(seq - lastSeq)
		if flags&flagStart != 0 {
			if hasSeq && diff <= 0 && diff > -16 {
				continue
			}
		} else if hasSeq && diff <= 0 && diff > -100000 {
			continue
		}
		lastSeq = seq
		hasSeq = true
		lastValidPkt = time.Now()

		if len(scaled) < len(payload) {
			scaled = make([]byte, len(payload))
		}
		scalePCM(scaled[:len(payload)], payload, gain)
		pl.write(scaled[:len(payload)], prebufPackets)
	}
	pl.close("signal")
}
