package main

import (
	"context"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"log"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"github.com/godbus/dbus/v5"
	"github.com/godbus/dbus/v5/introspect"
)

const (
	bluezService = "org.bluez"
	profilePath  = dbus.ObjectPath("/org/bluez/q13wremote/hid")
	agentPath    = dbus.ObjectPath("/org/bluez/q13wremote/agent")
	uuidHID      = "00001124-0000-1000-8000-00805f9b34fb"

	afBluetooth   = 31
	sockSeqpacket = 5
	btprotoL2cap  = 0
	solBluetooth  = 274
	btSecurity    = 4
	btSecurityLow = 1

	psmHIDCtrl = 0x0011
	psmHIDIntr = 0x0013

	dialTimeout          = 3500 * time.Millisecond
	dialMaxAttempts      = 3
	dialRetryDelay       = 600 * time.Millisecond
	proactiveSettleDelay = 850 * time.Millisecond
)

func isTransientDialErr(err error) bool {
	return errors.Is(err, syscall.ECONNREFUSED) ||
		errors.Is(err, syscall.EHOSTDOWN) ||
		errors.Is(err, syscall.ENOTCONN) ||
		errors.Is(err, syscall.EAGAIN) ||
		errors.Is(err, syscall.EBUSY) ||
		errors.Is(err, syscall.ETIMEDOUT)
}

// combined report map: report 1 keyboard (0x00..0x73), report 2 consumer (0x0000..0x029c)
var hidReportMap = []byte{
	// keyboard report id 1
	0x05, 0x01, // usage page (generic desktop)
	0x09, 0x06, // usage (keyboard)
	0xA1, 0x01, // collection (application)
	0x85, 0x01, // report id (1)
	0x05, 0x07, // usage page (keyboard/keypad)
	0x19, 0xE0, // usage min (left ctrl)
	0x29, 0xE7, // usage max (right gui)
	0x15, 0x00, // logical min (0)
	0x25, 0x01, // logical max (1)
	0x75, 0x01, // report size (1)
	0x95, 0x08, // report count (8)
	0x81, 0x02, // input (data, var, abs)
	0x95, 0x01, // report count (1)
	0x75, 0x08, // report size (8)
	0x81, 0x01, // input (const)
	0x95, 0x06, // report count (6)
	0x75, 0x08, // report size (8)
	0x15, 0x00, // logical min (0)
	0x25, 0x73, // logical max (0x73)
	0x05, 0x07, // usage page (keyboard/keypad)
	0x19, 0x00, // usage min (0x00)
	0x29, 0x73, // usage max (0x73)
	0x81, 0x00, // input (data, array)
	0xC0, // end collection

	// consumer control report id 2
	0x05, 0x0C, // usage page (consumer)
	0x09, 0x01, // usage (consumer control)
	0xA1, 0x01, // collection (application)
	0x85, 0x02, // report id (2)
	0x15, 0x00, // logical min (0)
	0x26, 0x9C, 0x02, // logical max (0x029c)
	0x19, 0x00, // usage min (0)
	0x2A, 0x9C, 0x02, // usage max (0x029c)
	0x75, 0x10, // report size (16)
	0x95, 0x01, // report count (1)
	0x81, 0x00, // input (data, array)
	0xC0, // end collection
}

var blockedAudioPrefixes = []string{
	"0000110d", // adv audio dist (a2dp avdtp)
	"0000110b", // a2dp sink
	"0000110a", // a2dp source
	"0000110c", // avrcp target
	"0000110e", // avrcp controller
	"0000110f", // avrcp
	"0000111e", // hfp
	"0000111f", // hfp ag
	"00001108", // hsp
	"00001112", // hsp ag
}

func buildHIDServiceRecord(reportMap []byte) string {
	hexDesc := strings.ToUpper(hex.EncodeToString(reportMap))
	return `<?xml version="1.0" encoding="UTF-8" ?>
<record>
  <attribute id="0x0001">
    <sequence>
      <uuid value="0x1124" />
    </sequence>
  </attribute>
  <attribute id="0x0004">
    <sequence>
      <sequence>
        <uuid value="0x0100" />
        <uint16 value="0x0011" />
      </sequence>
      <sequence>
        <uuid value="0x0011" />
      </sequence>
    </sequence>
  </attribute>
  <attribute id="0x0005">
    <sequence>
      <uuid value="0x1002" />
    </sequence>
  </attribute>
  <attribute id="0x0006">
    <sequence>
      <uint16 value="0x656e" />
      <uint16 value="0x006a" />
      <uint16 value="0x0100" />
    </sequence>
  </attribute>
  <attribute id="0x0009">
    <sequence>
      <sequence>
        <uuid value="0x1124" />
        <uint16 value="0x0100" />
      </sequence>
    </sequence>
  </attribute>
  <attribute id="0x000d">
    <sequence>
      <sequence>
        <sequence>
          <uuid value="0x0100" />
          <uint16 value="0x0013" />
        </sequence>
        <sequence>
          <uuid value="0x0011" />
        </sequence>
      </sequence>
    </sequence>
  </attribute>
  <attribute id="0x0100">
    <text value="Q13W Remote" />
  </attribute>
  <attribute id="0x0101">
    <text value="Bluetooth HID Remote" />
  </attribute>
  <attribute id="0x0102">
    <text value="Q13W" />
  </attribute>
  <attribute id="0x0201">
    <uint16 value="0x0111" />
  </attribute>
  <attribute id="0x0202">
    <uint8 value="0x40" />
  </attribute>
  <attribute id="0x0203">
    <uint8 value="0x00" />
  </attribute>
  <attribute id="0x0204">
    <boolean value="true" />
  </attribute>
  <attribute id="0x0205">
    <boolean value="true" />
  </attribute>
  <attribute id="0x0206">
    <sequence>
      <sequence>
        <uint8 value="0x22" />
        <text encoding="hex" value="` + hexDesc + `" />
      </sequence>
    </sequence>
  </attribute>
  <attribute id="0x0207">
    <sequence>
      <sequence>
        <uint16 value="0x0409" />
        <uint16 value="0x0100" />
      </sequence>
    </sequence>
  </attribute>
  <attribute id="0x0209">
    <boolean value="true" />
  </attribute>
  <attribute id="0x020c">
    <uint16 value="0x0c80" />
  </attribute>
  <attribute id="0x020d">
    <boolean value="true" />
  </attribute>
  <attribute id="0x020e">
    <boolean value="false" />
  </attribute>
</record>`
}

func parseMAC(s string) ([6]byte, bool, error) {
	s = strings.TrimSpace(s)
	if s == "" {
		return [6]byte{}, false, nil
	}
	parts := strings.Split(s, ":")
	if len(parts) != 6 {
		return [6]byte{}, false, fmt.Errorf("invalid mac %q", s)
	}
	var out [6]byte
	for i := 0; i < 6; i++ {
		v, err := strconv.ParseUint(parts[i], 16, 8)
		if err != nil {
			return [6]byte{}, false, fmt.Errorf("invalid mac byte %q: %w", parts[i], err)
		}
		out[5-i] = byte(v) // little-endian bdaddr for kernel sockaddr_l2
	}
	return out, true, nil
}

func macToDevPath(s string) string {
	s = strings.TrimSpace(s)
	if s == "" {
		return ""
	}
	return "/org/bluez/hci0/dev_" + strings.ReplaceAll(strings.ToUpper(s), ":", "_")
}

func makeSockaddrL2(psm uint16, bdaddrLE [6]byte) [14]byte {
	var sa [14]byte
	binary.LittleEndian.PutUint16(sa[0:2], afBluetooth)
	binary.LittleEndian.PutUint16(sa[2:4], psm)
	copy(sa[4:10], bdaddrLE[:])
	return sa
}

func setBTSecurityLow(fd int) error {
	sec := [2]byte{btSecurityLow, 0}
	_, _, errno := syscall.Syscall6(
		syscall.SYS_SETSOCKOPT,
		uintptr(fd),
		uintptr(solBluetooth),
		uintptr(btSecurity),
		uintptr(unsafe.Pointer(&sec[0])),
		uintptr(len(sec)),
		0,
	)
	if errno != 0 {
		return errno
	}
	return nil
}

func setSendTimeout(fd int, d time.Duration) {
	tv := syscall.NsecToTimeval(d.Nanoseconds())
	_ = syscall.SetsockoptTimeval(fd, syscall.SOL_SOCKET, syscall.SO_SNDTIMEO, &tv)
}

func socketL2CAP() (int, error) {
	r, _, errno := syscall.Syscall(syscall.SYS_SOCKET, afBluetooth, sockSeqpacket, btprotoL2cap)
	if errno != 0 {
		return -1, errno
	}
	fd := int(r)
	if err := setBTSecurityLow(fd); err != nil {
		log.Printf("hid: setsockopt BT_SECURITY low warning: %v", err)
	}
	setSendTimeout(fd, 2*time.Second)
	return fd, nil
}

func listenL2CAP(psm uint16) (int, error) {
	fd, err := socketL2CAP()
	if err != nil {
		return -1, fmt.Errorf("socket psm 0x%04x: %w", psm, err)
	}
	_ = syscall.SetsockoptInt(fd, syscall.SOL_SOCKET, syscall.SO_REUSEADDR, 1)

	sa := makeSockaddrL2(psm, [6]byte{})
	if _, _, errno := syscall.Syscall(syscall.SYS_BIND, uintptr(fd), uintptr(unsafe.Pointer(&sa[0])), uintptr(len(sa))); errno != 0 {
		_ = syscall.Close(fd)
		return -1, fmt.Errorf("bind psm 0x%04x: %w", psm, errno)
	}
	if _, _, errno := syscall.Syscall(syscall.SYS_LISTEN, uintptr(fd), 4, 0); errno != 0 {
		_ = syscall.Close(fd)
		return -1, fmt.Errorf("listen psm 0x%04x: %w", psm, errno)
	}
	return fd, nil
}

func acceptL2CAP(listenFD int) (int, [6]byte, error) {
	var sa [14]byte
	saLen := uint32(len(sa))
	r, _, errno := syscall.Syscall(
		syscall.SYS_ACCEPT,
		uintptr(listenFD),
		uintptr(unsafe.Pointer(&sa[0])),
		uintptr(unsafe.Pointer(&saLen)),
	)
	if errno != 0 {
		return -1, [6]byte{}, errno
	}
	var bdaddrLE [6]byte
	copy(bdaddrLE[:], sa[4:10])
	fd := int(r)
	setSendTimeout(fd, 2*time.Second)
	return fd, bdaddrLE, nil
}

func formatBDAddrLE(b [6]byte) string {
	return fmt.Sprintf("%02X:%02X:%02X:%02X:%02X:%02X", b[5], b[4], b[3], b[2], b[1], b[0])
}

type hidProfile struct{}

func (p *hidProfile) Release() *dbus.Error {
	log.Printf("hid: bluez profile released")
	return nil
}

func (p *hidProfile) NewConnection(device dbus.ObjectPath, fd dbus.UnixFD, props map[string]dbus.Variant) *dbus.Error {
	log.Printf("hid: bluez profile NewConnection (unused stub): %s", device)
	_ = syscall.Close(int(fd))
	return nil
}

func (p *hidProfile) RequestDisconnection(device dbus.ObjectPath) *dbus.Error {
	log.Printf("hid: bluez profile RequestDisconnection: %s", device)
	return nil
}

type hidAgent struct {
	blockDevPath string
}

func (a *hidAgent) Release() *dbus.Error {
	log.Printf("hid: agent released")
	return nil
}

func (a *hidAgent) Cancel() *dbus.Error {
	log.Printf("hid: agent cancelled")
	return nil
}

func (a *hidAgent) RequestPinCode(device dbus.ObjectPath) (string, *dbus.Error) {
	log.Printf("hid: agent RequestPinCode %s", device)
	return "0000", nil
}

func (a *hidAgent) DisplayPinCode(device dbus.ObjectPath, pincode string) *dbus.Error {
	log.Printf("hid: agent DisplayPinCode %s", device)
	return nil
}

func (a *hidAgent) RequestPasskey(device dbus.ObjectPath) (uint32, *dbus.Error) {
	log.Printf("hid: agent RequestPasskey %s", device)
	return 0, nil
}

func (a *hidAgent) DisplayPasskey(device dbus.ObjectPath, passkey uint32, entered uint16) *dbus.Error {
	log.Printf("hid: agent DisplayPasskey %s", device)
	return nil
}

func (a *hidAgent) RequestConfirmation(device dbus.ObjectPath, passkey uint32) *dbus.Error {
	log.Printf("hid: agent RequestConfirmation %s (accepted)", device)
	return nil
}

func (a *hidAgent) RequestAuthorization(device dbus.ObjectPath) *dbus.Error {
	log.Printf("hid: agent RequestAuthorization %s (accepted)", device)
	return nil
}

func (a *hidAgent) AuthorizeService(device dbus.ObjectPath, uuid string) *dbus.Error {
	u := strings.ToLower(uuid)
	if a.blockDevPath != "" && strings.EqualFold(string(device), a.blockDevPath) {
		for _, pref := range blockedAudioPrefixes {
			if strings.HasPrefix(u, pref) {
				log.Printf("hid: agent rejected audio uuid=%s for %s", uuid, device)
				return dbus.NewError("org.bluez.Error.Rejected", []any{"audio blocked for projector"})
			}
		}
	}
	log.Printf("hid: agent authorized uuid=%s for %s", uuid, device)
	return nil
}

type hidStatus struct {
	Enabled       bool   `json:"enabled"`
	Connected     bool   `json:"connected"`
	CtrlConnected bool   `json:"ctrl_connected"`
	IntrConnected bool   `json:"intr_connected"`
	Registered    bool   `json:"registered"`
	Transport     string `json:"transport"`
	LastKey       string `json:"last_key,omitempty"`
}

type hidServer struct {
	conn         *dbus.Conn
	peerLE       [6]byte
	hasPeer      bool
	blockDevPath string

	regMu        sync.Mutex
	exported     bool
	registered   bool
	ctrlListenFD int
	intrListenFD int

	mu        sync.Mutex
	ctrlFD    int
	intrFD    int
	ctrlEpoch uint64
	intrEpoch uint64
	pressMu   sync.Mutex
	lastKey   string
	closing   bool

	ctx    context.Context
	cancel context.CancelFunc
	sigCh  chan *dbus.Signal
}

func newHIDServer(peerMAC, blockA2dpMAC string) (*hidServer, error) {
	peerLE, hasPeer, err := parseMAC(peerMAC)
	if err != nil {
		return nil, fmt.Errorf("parse -peer: %w", err)
	}
	if _, _, err := parseMAC(blockA2dpMAC); err != nil {
		return nil, fmt.Errorf("parse -block-a2dp-mac: %w", err)
	}
	conn, err := dbus.SystemBus()
	if err != nil {
		return nil, fmt.Errorf("connect system bus: %w", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	return &hidServer{
		conn:         conn,
		peerLE:       peerLE,
		hasPeer:      hasPeer,
		blockDevPath: macToDevPath(blockA2dpMAC),
		ctrlListenFD: -1,
		intrListenFD: -1,
		ctrlFD:       -1,
		intrFD:       -1,
		ctx:          ctx,
		cancel:       cancel,
		sigCh:        make(chan *dbus.Signal, 16),
	}, nil
}

func (s *hidServer) start() error {
	if err := s.startSockets(); err != nil {
		return err
	}
	if err := s.conn.AddMatchSignal(
		dbus.WithMatchInterface("org.freedesktop.DBus"),
		dbus.WithMatchMember("NameOwnerChanged"),
		dbus.WithMatchArg(0, bluezService),
	); err != nil {
		log.Printf("hid: dbus NameOwnerChanged match warning: %v", err)
	}
	s.conn.Signal(s.sigCh)
	go s.watchBlueZ()
	go s.registerBlueZWithRetry(s.ctx, 15, 2*time.Second)
	return nil
}

func (s *hidServer) startSockets() error {
	if s.ctrlListenFD < 0 {
		fd, err := listenL2CAP(psmHIDCtrl)
		if err != nil {
			return err
		}
		s.ctrlListenFD = fd
		log.Printf("hid: l2cap listen psm 0x%04x ok", psmHIDCtrl)
		go s.acceptCtrlLoop(fd)
	}
	if s.intrListenFD < 0 {
		fd, err := listenL2CAP(psmHIDIntr)
		if err != nil {
			return err
		}
		s.intrListenFD = fd
		log.Printf("hid: l2cap listen psm 0x%04x ok", psmHIDIntr)
		go s.acceptIntrLoop(fd)
	}
	return nil
}

func (s *hidServer) watchBlueZ() {
	for {
		select {
		case <-s.ctx.Done():
			return
		case sig := <-s.sigCh:
			if sig == nil || len(sig.Body) < 3 {
				continue
			}
			name, ok1 := sig.Body[0].(string)
			newOwner, ok2 := sig.Body[2].(string)
			if !ok1 || !ok2 || name != bluezService {
				continue
			}
			if newOwner == "" {
				log.Printf("hid: org.bluez disappeared")
				s.regMu.Lock()
				s.registered = false
				s.regMu.Unlock()
				continue
			}
			log.Printf("hid: org.bluez appeared (%s), re-registering", newOwner)
			s.regMu.Lock()
			s.registered = false
			s.regMu.Unlock()
			go s.registerBlueZWithRetry(s.ctx, 10, 1*time.Second)
		}
	}
}

func (s *hidServer) registerBlueZWithRetry(ctx context.Context, attempts int, delay time.Duration) {
	for i := 1; i <= attempts; i++ {
		if ctx.Err() != nil {
			return
		}
		err := s.registerBlueZ()
		if err == nil {
			return
		}
		log.Printf("hid: register bluez attempt %d/%d failed: %v", i, attempts, err)
		if i < attempts {
			select {
			case <-ctx.Done():
				return
			case <-time.After(delay):
			}
		}
	}
}

func (s *hidServer) registerBlueZ() error {
	s.regMu.Lock()
	defer s.regMu.Unlock()

	if !s.exported {
		if err := s.conn.Export(&hidProfile{}, profilePath, "org.bluez.Profile1"); err != nil {
			return fmt.Errorf("export profile: %w", err)
		}
		_ = s.conn.Export(introspect.NewIntrospectable(profileIntrospect()), profilePath, "org.freedesktop.DBus.Introspectable")

		ag := &hidAgent{blockDevPath: s.blockDevPath}
		if err := s.conn.Export(ag, agentPath, "org.bluez.Agent1"); err != nil {
			return fmt.Errorf("export agent: %w", err)
		}
		_ = s.conn.Export(introspect.NewIntrospectable(agentIntrospect()), agentPath, "org.freedesktop.DBus.Introspectable")
		s.exported = true
	}

	bluez := s.conn.Object(bluezService, "/org/bluez")
	opts := map[string]dbus.Variant{
		"Name":                  dbus.MakeVariant("Q13W Remote"),
		"Role":                  dbus.MakeVariant("server"),
		"RequireAuthentication": dbus.MakeVariant(false),
		"RequireAuthorization":  dbus.MakeVariant(false),
		"ServiceRecord":         dbus.MakeVariant(buildHIDServiceRecord(hidReportMap)),
	}
	if call := bluez.Call("org.bluez.ProfileManager1.RegisterProfile", 0, profilePath, uuidHID, opts); call.Err != nil {
		if !strings.Contains(call.Err.Error(), "AlreadyExists") {
			return fmt.Errorf("RegisterProfile: %w", call.Err)
		}
		_ = bluez.Call("org.bluez.ProfileManager1.UnregisterProfile", 0, profilePath).Err
		if call2 := bluez.Call("org.bluez.ProfileManager1.RegisterProfile", 0, profilePath, uuidHID, opts); call2.Err != nil {
			return fmt.Errorf("RegisterProfile retry: %w", call2.Err)
		}
	}
	log.Printf("hid: bluez ProfileManager1.RegisterProfile ok")

	if call := bluez.Call("org.bluez.AgentManager1.RegisterAgent", 0, agentPath, "NoInputNoOutput"); call.Err != nil {
		if !strings.Contains(call.Err.Error(), "AlreadyExists") {
			return fmt.Errorf("RegisterAgent: %w", call.Err)
		}
	}
	log.Printf("hid: bluez AgentManager1.RegisterAgent ok")

	if call := bluez.Call("org.bluez.AgentManager1.RequestDefaultAgent", 0, agentPath); call.Err != nil {
		return fmt.Errorf("RequestDefaultAgent: %w", call.Err)
	}
	s.registered = true
	log.Printf("hid: bluez AgentManager1.RequestDefaultAgent ok (block_a2dp=%v)", s.blockDevPath != "")
	return nil
}

func (s *hidServer) close() {
	s.cancel()
	s.mu.Lock()
	s.closing = true
	ctrlFD, intrFD := s.ctrlFD, s.intrFD
	ctrlL, intrL := s.ctrlListenFD, s.intrListenFD
	s.ctrlFD, s.intrFD = -1, -1
	s.ctrlListenFD, s.intrListenFD = -1, -1
	s.mu.Unlock()

	for _, fd := range []int{ctrlFD, intrFD, ctrlL, intrL} {
		if fd >= 0 {
			_ = syscall.Close(fd)
		}
	}
	s.conn.RemoveSignal(s.sigCh)
	bluez := s.conn.Object(bluezService, "/org/bluez")
	_ = bluez.Call("org.bluez.AgentManager1.UnregisterAgent", 0, agentPath).Err
	_ = bluez.Call("org.bluez.ProfileManager1.UnregisterProfile", 0, profilePath).Err
	_ = s.conn.Close()
}

func (s *hidServer) setCtrlFD(fd int) uint64 {
	s.mu.Lock()
	old := s.ctrlFD
	s.ctrlFD = fd
	s.ctrlEpoch++
	epoch := s.ctrlEpoch
	s.mu.Unlock()
	if old >= 0 && old != fd {
		_ = syscall.Close(old)
	}
	return epoch
}

func (s *hidServer) setIntrFD(fd int) uint64 {
	s.mu.Lock()
	old := s.intrFD
	s.intrFD = fd
	s.intrEpoch++
	epoch := s.intrEpoch
	s.mu.Unlock()
	if old >= 0 && old != fd {
		_ = syscall.Close(old)
	}
	return epoch
}

func (s *hidServer) clearCtrlFD(epoch uint64, fd int) {
	s.mu.Lock()
	if s.ctrlEpoch == epoch && s.ctrlFD == fd {
		s.ctrlFD = -1
	}
	s.mu.Unlock()
	_ = syscall.Close(fd)
}

func (s *hidServer) clearIntrFD(epoch uint64, fd int) {
	s.mu.Lock()
	if s.intrEpoch == epoch && s.intrFD == fd {
		s.intrFD = -1
	}
	s.mu.Unlock()
	_ = syscall.Close(fd)
}

func (s *hidServer) dropBothConnections() {
	s.mu.Lock()
	c, i := s.ctrlFD, s.intrFD
	s.ctrlFD = -1
	s.intrFD = -1
	s.ctrlEpoch++
	s.intrEpoch++
	s.mu.Unlock()
	if c >= 0 {
		_ = syscall.Close(c)
	}
	if i >= 0 {
		_ = syscall.Close(i)
	}
}

func (s *hidServer) acceptCtrlLoop(listenFD int) {
	for {
		fd, addr, err := acceptL2CAP(listenFD)
		if err != nil {
			s.mu.Lock()
			closing := s.closing
			s.mu.Unlock()
			if closing {
				return
			}
			log.Printf("hid: l2cap ctrl accept error: %v", err)
			time.Sleep(200 * time.Millisecond)
			continue
		}
		log.Printf("hid: l2cap ctrl connected from %s", formatBDAddrLE(addr))
		epoch := s.setCtrlFD(fd)
		go s.readCtrlLoop(epoch, fd)
	}
}

func (s *hidServer) acceptIntrLoop(listenFD int) {
	for {
		fd, addr, err := acceptL2CAP(listenFD)
		if err != nil {
			s.mu.Lock()
			closing := s.closing
			s.mu.Unlock()
			if closing {
				return
			}
			log.Printf("hid: l2cap intr accept error: %v", err)
			time.Sleep(200 * time.Millisecond)
			continue
		}
		log.Printf("hid: l2cap intr connected from %s", formatBDAddrLE(addr))
		epoch := s.setIntrFD(fd)
		go s.readIntrLoop(epoch, fd)
	}
}

func (s *hidServer) readCtrlLoop(epoch uint64, fd int) {
	defer func() {
		s.clearCtrlFD(epoch, fd)
		log.Printf("hid: l2cap ctrl disconnected")
	}()
	buf := make([]byte, 512)
	for {
		n, err := syscall.Read(fd, buf)
		if err != nil || n <= 0 {
			return
		}
		hdr := buf[0] >> 4
		param := buf[0] & 0x0f
		switch hdr {
		case 0x07, 0x09, 0x05: // SET_PROTOCOL, SET_IDLE, SET_REPORT
			_, _ = syscall.Write(fd, []byte{0x00})
		case 0x06: // GET_PROTOCOL
			_, _ = syscall.Write(fd, []byte{0xA0, 0x01})
		case 0x04: // GET_REPORT
			_, _ = syscall.Write(fd, []byte{0x00})
		case 0x01: // HID_CONTROL
			if param == 0x05 { // VIRTUAL_CABLE_UNPLUG
				log.Printf("hid: virtual cable unplug")
				return
			}
		}
	}
}

func (s *hidServer) readIntrLoop(epoch uint64, fd int) {
	defer func() {
		s.clearIntrFD(epoch, fd)
		log.Printf("hid: l2cap intr disconnected")
	}()
	buf := make([]byte, 512)
	for {
		n, err := syscall.Read(fd, buf)
		if err != nil || n <= 0 {
			return
		}
	}
}

func (s *hidServer) ensureConnected(ctx context.Context) (int, error) {
	s.mu.Lock()
	fd := s.intrFD
	hasPeer := s.hasPeer
	peerLE := s.peerLE
	s.mu.Unlock()
	if fd >= 0 {
		return fd, nil
	}
	if !hasPeer {
		return -1, fmt.Errorf("intr channel not connected and -peer not set")
	}

	s.dropBothConnections()

	var ctrlFD, intrFD int
	var lastErr error
	for attempt := 1; attempt <= dialMaxAttempts; attempt++ {
		log.Printf("hid: dialing classic hid ctrl+intr to peer (attempt %d/%d)", attempt, dialMaxAttempts)
		ctrlFD, lastErr = dialL2CAPContext(ctx, psmHIDCtrl, peerLE, dialTimeout)
		if lastErr == nil {
			intrFD, lastErr = dialL2CAPContext(ctx, psmHIDIntr, peerLE, dialTimeout)
			if lastErr != nil {
				_ = syscall.Close(ctrlFD)
				lastErr = fmt.Errorf("dial intr: %w", lastErr)
			}
		} else {
			lastErr = fmt.Errorf("dial ctrl: %w", lastErr)
		}
		if lastErr == nil {
			break
		}
		if attempt < dialMaxAttempts && isTransientDialErr(lastErr) && ctx.Err() == nil {
			log.Printf("hid: dial attempt %d/%d failed (%v), retrying", attempt, dialMaxAttempts, lastErr)
			select {
			case <-ctx.Done():
				return -1, ctx.Err()
			case <-time.After(dialRetryDelay):
			}
			continue
		}
		return -1, lastErr
	}
	cEpoch := s.setCtrlFD(ctrlFD)
	iEpoch := s.setIntrFD(intrFD)
	go s.readCtrlLoop(cEpoch, ctrlFD)
	go s.readIntrLoop(iEpoch, intrFD)
	log.Printf("hid: classic hid proactive connect ok")
	select {
	case <-ctx.Done():
		return -1, ctx.Err()
	case <-time.After(proactiveSettleDelay):
	}
	return intrFD, nil
}

func (s *hidServer) status() hidStatus {
	s.mu.Lock()
	ctrl := s.ctrlFD >= 0
	intr := s.intrFD >= 0
	last := s.lastKey
	s.mu.Unlock()
	s.regMu.Lock()
	reg := s.registered
	s.regMu.Unlock()
	return hidStatus{
		Enabled:       true,
		Connected:     intr,
		CtrlConnected: ctrl,
		IntrConnected: intr,
		Registered:    reg,
		Transport:     "classic_hid",
		LastKey:       last,
	}
}

func (s *hidServer) writeReportPair(ctx context.Context, fd int, down, up []byte, holdMs int) error {
	if _, err := syscall.Write(fd, down); err != nil {
		return err
	}
	select {
	case <-ctx.Done():
		_, _ = syscall.Write(fd, up)
		return ctx.Err()
	case <-time.After(time.Duration(holdMs) * time.Millisecond):
	}
	if _, err := syscall.Write(fd, up); err != nil {
		return err
	}
	return nil
}

func (s *hidServer) sendKey(ctx context.Context, spec keySpec, holdMs int) error {
	s.pressMu.Lock()
	defer s.pressMu.Unlock()

	if err := ctx.Err(); err != nil {
		return err
	}

	var down, up []byte
	switch spec.Report {
	case 1:
		down = []byte{0xA1, 0x01, 0x00, 0x00, byte(spec.Usage), 0, 0, 0, 0, 0}
		up = []byte{0xA1, 0x01, 0, 0, 0, 0, 0, 0, 0, 0}
	case 2:
		down = []byte{0xA1, 0x02, byte(spec.Usage & 0xff), byte((spec.Usage >> 8) & 0xff)}
		up = []byte{0xA1, 0x02, 0x00, 0x00}
	default:
		return fmt.Errorf("unsupported report id %d", spec.Report)
	}

	fd, err := s.ensureConnected(ctx)
	if err != nil {
		return err
	}
	if err := s.writeReportPair(ctx, fd, down, up, holdMs); err != nil {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		log.Printf("hid: l2cap write failed (%v), reconnecting once", err)
		s.dropBothConnections()

		fd2, err2 := s.ensureConnected(ctx)
		if err2 != nil {
			return fmt.Errorf("reconnect failed: %w", err2)
		}
		if err3 := s.writeReportPair(ctx, fd2, down, up, holdMs); err3 != nil {
			return fmt.Errorf("retry write failed: %w", err3)
		}
	}

	s.mu.Lock()
	s.lastKey = spec.Name
	s.mu.Unlock()
	return nil
}

func profileIntrospect() *introspect.Node {
	return &introspect.Node{
		Name: string(profilePath),
		Interfaces: []introspect.Interface{
			introspect.IntrospectData,
			{
				Name: "org.bluez.Profile1",
				Methods: []introspect.Method{
					{Name: "Release"},
					{
						Name: "NewConnection",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
							{Name: "fd", Type: "h", Direction: "in"},
							{Name: "fd_properties", Type: "a{sv}", Direction: "in"},
						},
					},
					{
						Name: "RequestDisconnection",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
						},
					},
				},
			},
		},
	}
}

func agentIntrospect() *introspect.Node {
	return &introspect.Node{
		Name: string(agentPath),
		Interfaces: []introspect.Interface{
			introspect.IntrospectData,
			{
				Name: "org.bluez.Agent1",
				Methods: []introspect.Method{
					{Name: "Release"},
					{Name: "Cancel"},
					{
						Name: "RequestPinCode",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
							{Name: "pincode", Type: "s", Direction: "out"},
						},
					},
					{
						Name: "DisplayPinCode",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
							{Name: "pincode", Type: "s", Direction: "in"},
						},
					},
					{
						Name: "RequestPasskey",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
							{Name: "passkey", Type: "u", Direction: "out"},
						},
					},
					{
						Name: "DisplayPasskey",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
							{Name: "passkey", Type: "u", Direction: "in"},
							{Name: "entered", Type: "q", Direction: "in"},
						},
					},
					{
						Name: "RequestConfirmation",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
							{Name: "passkey", Type: "u", Direction: "in"},
						},
					},
					{
						Name: "RequestAuthorization",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
						},
					},
					{
						Name: "AuthorizeService",
						Args: []introspect.Arg{
							{Name: "device", Type: "o", Direction: "in"},
							{Name: "uuid", Type: "s", Direction: "in"},
						},
					},
				},
			},
		},
	}
}
