package main

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/binary"
	"io"
	"log"
	"net"
	"os"
	"os/exec"
	"sync"
	"time"
)

const (
	audioMagic      = "Q13A"
	audioHeaderSize = 16
	audioFlagStop   = 1
	audioFlagStart  = 2
	audioSeqWindow  = 200
)

type audioConfig struct {
	Enabled       bool
	ListenAddr    string
	Device        string
	BufferUS      int
	PeriodUS      int
	PrebufPackets int
	IdleTimeout   time.Duration
	Token         string
}

type audioStatus struct {
	Enabled         bool   `json:"enabled"`
	AplayActive     bool   `json:"aplay_active"`
	PacketsReceived uint64 `json:"packets_received"`
	LastPacketAgeMs int64  `json:"last_packet_age_ms"`
	LastError       string `json:"last_error,omitempty"`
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

type audioPlayer struct {
	mu       sync.Mutex
	device   string
	bufferUS int
	periodUS int
	cmd      *exec.Cmd
	stdin    io.WriteCloser
	prebuf   [][]byte
}

func (p *audioPlayer) hasPendingOrOpen() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.stdin != nil || len(p.prebuf) > 0
}

func (p *audioPlayer) isActive() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.stdin != nil
}

func (p *audioPlayer) openLocked() error {
	args := []string{
		"-q",
		"-D", p.device,
		"-t", "raw",
		"-f", "S16_LE",
		"-c", "2",
		"-r", "48000",
		"-B", intToStr(p.bufferUS),
		"-F", intToStr(p.periodUS),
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
	log.Printf("audio: aplay started (pid=%d device=%s buf=%dus)", cmd.Process.Pid, p.device, p.bufferUS)
	for _, chunk := range p.prebuf {
		if _, err := p.stdin.Write(chunk); err != nil {
			p.closeLocked("write prebuf failed")
			return err
		}
	}
	p.prebuf = p.prebuf[:0]
	return nil
}

func (p *audioPlayer) write(pcm []byte, prebufPackets int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.stdin == nil {
		cp := make([]byte, len(pcm))
		copy(cp, pcm)
		p.prebuf = append(p.prebuf, cp)
		if len(p.prebuf) >= prebufPackets {
			if err := p.openLocked(); err != nil {
				log.Printf("audio: aplay open error: %v", err)
				p.prebuf = p.prebuf[:0]
			}
		}
		return
	}
	if _, err := p.stdin.Write(pcm); err != nil {
		log.Printf("audio: aplay write error: %v", err)
		p.closeLocked("write error")
	}
}

func (p *audioPlayer) close(reason string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.closeLocked(reason)
}

func (p *audioPlayer) closeLocked(reason string) {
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
		log.Printf("audio: aplay stopped (%s)", reason)
	}
}

func intToStr(n int) string {
	if n == 0 {
		return "0"
	}
	neg := n < 0
	if neg {
		n = -n
	}
	var buf [20]byte
	i := len(buf)
	for n > 0 {
		i--
		buf[i] = byte('0' + n%10)
		n /= 10
	}
	if neg {
		i--
		buf[i] = '-'
	}
	return string(buf[i:])
}

type audioSeqState struct {
	lastSeq uint32
	hasSeq  bool
}

func (s *audioSeqState) accept(seq uint32, flags uint16) bool {
	diff := int32(seq - s.lastSeq)
	if flags&audioFlagStart != 0 {
		if s.hasSeq && diff <= 0 && diff > -16 {
			return false
		}
	} else if s.hasSeq && diff <= 0 && diff > -audioSeqWindow {
		return false
	}
	s.lastSeq = seq
	s.hasSeq = true
	return true
}

func (s *audioSeqState) reset() {
	s.lastSeq = 0
	s.hasSeq = false
}

func parseAudioPacket(buf []byte, authTag []byte) (seq uint32, gain, flags uint16, payload []byte, ok bool) {
	if len(buf) < audioHeaderSize || string(buf[:4]) != audioMagic {
		return 0, 0, 0, nil, false
	}
	if subtle.ConstantTimeCompare(buf[4:8], authTag) != 1 {
		return 0, 0, 0, nil, false
	}
	seq = binary.BigEndian.Uint32(buf[8:12])
	gain = binary.BigEndian.Uint16(buf[12:14])
	flags = binary.BigEndian.Uint16(buf[14:16])
	if flags&audioFlagStop != 0 {
		return seq, gain, flags, nil, true
	}
	payload = buf[audioHeaderSize:]
	if len(payload) == 0 || len(payload)%4 != 0 {
		return 0, 0, 0, nil, false
	}
	return seq, gain, flags, payload, true
}

type audioReceiver struct {
	cfg     audioConfig
	authTag []byte
	player  *audioPlayer

	mu          sync.Mutex
	enabled     bool
	packetsRecv uint64
	lastPktAt   time.Time
	lastErr     string
	conn        *net.UDPConn
	done        chan struct{}
	started     bool
}

func newAudioReceiver(cfg audioConfig) *audioReceiver {
	r := &audioReceiver{
		cfg: cfg,
		player: &audioPlayer{
			device:   cfg.Device,
			bufferUS: cfg.BufferUS,
			periodUS: cfg.PeriodUS,
		},
		done: make(chan struct{}),
	}
	if cfg.Enabled && cfg.ListenAddr != "" && cfg.Token != "" {
		sum := sha256.Sum256([]byte(cfg.Token))
		r.authTag = sum[:4]
		r.enabled = true
	} else if cfg.Enabled && cfg.ListenAddr != "" && cfg.Token == "" {
		r.lastErr = "Q13W_MCP_TOKEN not set"
	}
	return r
}

func (r *audioReceiver) status() audioStatus {
	r.mu.Lock()
	defer r.mu.Unlock()
	age := int64(-1)
	if !r.lastPktAt.IsZero() {
		age = time.Since(r.lastPktAt).Milliseconds()
	}
	return audioStatus{
		Enabled:         r.enabled,
		AplayActive:     r.player.isActive(),
		PacketsReceived: r.packetsRecv,
		LastPacketAgeMs: age,
		LastError:       r.lastErr,
	}
}

func (r *audioReceiver) start(ctx context.Context) error {
	if !r.enabled {
		if r.lastErr != "" {
			log.Printf("audio: disabled (%s)", r.lastErr)
		} else {
			log.Printf("audio: disabled")
		}
		return nil
	}
	addr, err := net.ResolveUDPAddr("udp", r.cfg.ListenAddr)
	if err != nil {
		r.setError(err.Error())
		return err
	}
	conn, err := net.ListenUDP("udp", addr)
	if err != nil {
		r.setError(err.Error())
		return err
	}
	_ = conn.SetReadBuffer(131072)

	r.mu.Lock()
	r.conn = conn
	r.started = true
	r.mu.Unlock()

	log.Printf("audio: listening on %s (device=%s buf=%dus period=%dus prebuf=%d idle=%s)",
		r.cfg.ListenAddr, r.cfg.Device, r.cfg.BufferUS, r.cfg.PeriodUS, r.cfg.PrebufPackets, r.cfg.IdleTimeout)

	go r.loop(ctx, conn)
	go func() {
		<-ctx.Done()
		_ = conn.Close()
	}()
	return nil
}

func (r *audioReceiver) stop() {
	r.mu.Lock()
	conn := r.conn
	started := r.started
	r.conn = nil
	r.started = false
	r.mu.Unlock()
	if conn != nil {
		_ = conn.Close()
	}
	if started {
		<-r.done
	}
	r.player.close("shutdown")
}

func (r *audioReceiver) setError(msg string) {
	r.mu.Lock()
	r.lastErr = msg
	r.mu.Unlock()
}

func (r *audioReceiver) loop(ctx context.Context, conn *net.UDPConn) {
	defer close(r.done)
	defer r.player.close("exit")

	buf := make([]byte, 8192)
	scaled := make([]byte, 8192)
	var seqState audioSeqState
	var lastValidPkt time.Time

	for {
		if r.player.hasPendingOrOpen() {
			if !lastValidPkt.IsZero() {
				deadline := lastValidPkt.Add(r.cfg.IdleTimeout)
				if !time.Now().Before(deadline) {
					r.player.close("idle")
					seqState.reset()
					lastValidPkt = time.Time{}
					continue
				}
				_ = conn.SetReadDeadline(deadline)
			} else {
				_ = conn.SetReadDeadline(time.Now().Add(r.cfg.IdleTimeout))
			}
		} else {
			_ = conn.SetReadDeadline(time.Time{})
		}

		n, _, err := conn.ReadFromUDP(buf)
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			if ne, ok := err.(net.Error); ok && ne.Timeout() {
				r.player.close("idle")
				seqState.reset()
				lastValidPkt = time.Time{}
				continue
			}
			continue
		}

		seq, gain, flags, payload, ok := parseAudioPacket(buf[:n], r.authTag)
		if !ok {
			continue
		}
		if flags&audioFlagStop != 0 {
			r.player.close("stop flag")
			seqState.reset()
			lastValidPkt = time.Time{}
			continue
		}
		if !seqState.accept(seq, flags) {
			continue
		}

		now := time.Now()
		lastValidPkt = now
		r.mu.Lock()
		r.packetsRecv++
		r.lastPktAt = now
		r.lastErr = ""
		r.mu.Unlock()

		if len(scaled) < len(payload) {
			scaled = make([]byte, len(payload))
		}
		scalePCM(scaled[:len(payload)], payload, gain)
		r.player.write(scaled[:len(payload)], r.cfg.PrebufPackets)
	}
}
