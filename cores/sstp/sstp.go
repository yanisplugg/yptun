package sstp

import (
	"bufio"
	"context"
	"crypto/sha1"
	"crypto/sha256"
	"crypto/tls"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/sagernet/gvisor/pkg/buffer"
	"github.com/sagernet/gvisor/pkg/tcpip"
	"github.com/sagernet/gvisor/pkg/tcpip/adapters/gonet"
	"github.com/sagernet/gvisor/pkg/tcpip/header"
	"github.com/sagernet/gvisor/pkg/tcpip/network/ipv4"
	"github.com/sagernet/gvisor/pkg/tcpip/stack"
	"github.com/sagernet/gvisor/pkg/tcpip/transport/tcp"
	"github.com/sagernet/gvisor/pkg/tcpip/transport/udp"
)

const sstpNIC tcpip.NICID = 1

// LogWriter receives log lines; implemented on the Kotlin / host side.
type LogWriter interface{ WriteLog(line string) }

// Protector protects a socket fd from the VPN (VpnService.protect on Android).
type Protector interface{ Protect(fd int) bool }

type logBridge struct{ w LogWriter }

func (b logBridge) Write(p []byte) (int, error) { b.w.WriteLog(string(p)); return len(p), nil }

// Config describes an SSTP client profile serialized as JSON from Kotlin / Rust.
type Config struct {
	Server        string `json:"server"`
	Port          int    `json:"port"`
	Username      string `json:"username"`
	Password      string `json:"password"`
	SNI           string `json:"sni"`
	AllowInsecure bool   `json:"allow_insecure"`
}

var (
	globalMu        sync.Mutex
	globalRunning   atomic.Bool
	activeSess      *sstpSession
	logSinkMu       sync.RWMutex
	logSink         io.Writer = io.Discard
	protectorMu     sync.RWMutex
	globalProtector Protector
)

func Version() string { return "sstp-go/1.0" }

func SetLogWriter(w LogWriter) {
	logSinkMu.Lock()
	defer logSinkMu.Unlock()
	if w == nil {
		logSink = io.Discard
	} else {
		logSink = logBridge{w: w}
	}
}

func SetProtector(p Protector) {
	protectorMu.Lock()
	globalProtector = p
	protectorMu.Unlock()
}

func currentProtector() Protector {
	protectorMu.RLock()
	defer protectorMu.RUnlock()
	return globalProtector
}

func logf(format string, args ...any) {
	logSinkMu.RLock()
	w := logSink
	logSinkMu.RUnlock()
	if w == nil || w == io.Discard {
		return
	}
	log.New(w, "", 0).Printf(format, args...)
}

func parseAndNormalizeConfig(configJSON string) (Config, error) {
	var cfg Config
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return cfg, fmt.Errorf("sstp: invalid config JSON: %w", err)
	}
	cfg.Server = sanitizeHost(cfg.Server)
	if cfg.Server == "" {
		return cfg, errors.New("sstp: empty server")
	}
	if cfg.Port <= 0 || cfg.Port > 65535 {
		cfg.Port = 443
	}
	cfg.SNI = sanitizeHost(cfg.SNI)
	if cfg.SNI == "" {
		if ip := net.ParseIP(cfg.Server); ip == nil {
			cfg.SNI = cfg.Server
		}
	}
	return cfg, nil
}

// sanitizeHost strips scheme (https://, sstp://) and path/port suffix if a user pasted a URL.
func sanitizeHost(raw string) string {
	s := strings.TrimSpace(raw)
	for _, pref := range []string{"https://", "http://", "sstp://"} {
		if len(s) >= len(pref) && strings.EqualFold(s[:len(pref)], pref) {
			s = s[len(pref):]
			break
		}
	}
	if idx := strings.IndexByte(s, '/'); idx >= 0 {
		s = s[:idx]
	}
	if h, _, err := net.SplitHostPort(s); err == nil && h != "" {
		s = h
	}
	return strings.TrimSpace(strings.Trim(s, "[]"))
}

func isLoopbackHost(host string) bool {
	h := strings.TrimSpace(strings.Trim(host, "[]"))
	if strings.EqualFold(h, "localhost") {
		return true
	}
	ip := net.ParseIP(h)
	return ip != nil && ip.IsLoopback()
}

func protectedDialTCP(ctx context.Context, addr string) (net.Conn, error) {
	host, _, _ := net.SplitHostPort(addr)
	prot := currentProtector()
	dialer := &net.Dialer{
		Timeout: 12 * time.Second,
		KeepAlive: 30 * time.Second,
	}
	if prot != nil && !isLoopbackHost(host) {
		dialer.Control = func(_, _ string, rc syscall.RawConn) error {
			var ok bool
			err := rc.Control(func(fd uintptr) {
				ok = prot.Protect(int(fd))
			})
			if err != nil {
				return err
			}
			if !ok {
				logf("sstp: socket protect returned false (deferred)")
			}
			return nil
		}
	}
	return dialer.DialContext(ctx, "tcp", addr)
}

func dialSSTPTransport(ctx context.Context, cfg Config) (
	rawConn net.Conn,
	tlsConn *tls.Conn,
	br *bufio.Reader,
	certSHA256 [32]byte,
	certSHA1 [20]byte,
	err error,
) {
	target := net.JoinHostPort(cfg.Server, strconv.Itoa(cfg.Port))
	rc, err := protectedDialTCP(ctx, target)
	if err != nil {
		return nil, nil, nil, certSHA256, certSHA1, fmt.Errorf("sstp dial %s: %w", target, err)
	}
	tlsCfg := &tls.Config{
		ServerName:         cfg.SNI,
		InsecureSkipVerify: cfg.AllowInsecure,
		NextProtos:         []string{"http/1.1"},
		MinVersion:         tls.VersionTLS12,
	}
	tc := tls.Client(rc, tlsCfg)
	if dl, ok := ctx.Deadline(); ok {
		_ = tc.SetDeadline(dl)
	}
	if err := tc.HandshakeContext(ctx); err != nil {
		_ = rc.Close()
		return nil, nil, nil, certSHA256, certSHA1, fmt.Errorf("sstp tls %s: %w", target, err)
	}
	_ = tc.SetDeadline(time.Time{})

	state := tc.ConnectionState()
	if len(state.PeerCertificates) > 0 {
		raw := state.PeerCertificates[0].Raw
		certSHA256 = sha256.Sum256(raw)
		certSHA1 = sha1.Sum(raw)
	}

	hostHdr := cfg.SNI
	if hostHdr == "" {
		hostHdr = cfg.Server
	}
	if cfg.Port != 443 {
		hostHdr = net.JoinHostPort(hostHdr, strconv.Itoa(cfg.Port))
	}
	req := fmt.Sprintf(
		"SSTP_DUPLEX_POST /sra_{BA195980-CD49-458b-9E23-C84EE0ADCD75}/ HTTP/1.1\r\n"+
			"Host: %s\r\n"+
			"SSTPCORRELATIONID: {%s}\r\n"+
			"Content-Length: 18446744073709551615\r\n"+
			"\r\n",
		hostHdr, randomUUIDv4(),
	)
	if dl, ok := ctx.Deadline(); ok {
		_ = tc.SetDeadline(dl)
	}
	if _, err := io.WriteString(tc, req); err != nil {
		_ = tc.Close()
		return nil, nil, nil, certSHA256, certSHA1, fmt.Errorf("sstp http send: %w", err)
	}

	reader := bufio.NewReaderSize(tc, 64*1024)
	statusLine, err := reader.ReadString('\n')
	if err != nil {
		_ = tc.Close()
		return nil, nil, nil, certSHA256, certSHA1, fmt.Errorf("sstp http read status: %w", err)
	}
	for {
		line, err := reader.ReadString('\n')
		if err != nil {
			_ = tc.Close()
			return nil, nil, nil, certSHA256, certSHA1, fmt.Errorf("sstp http read headers: %w", err)
		}
		if line == "\r\n" || line == "\n" {
			break
		}
	}
	_ = tc.SetDeadline(time.Time{})

	if !strings.Contains(statusLine, " 200 ") && !strings.HasSuffix(strings.TrimSpace(statusLine), " 200") {
		_ = tc.Close()
		return nil, nil, nil, certSHA256, certSHA1, fmt.Errorf("sstp http rejected: %s", strings.TrimSpace(statusLine))
	}
	return rc, tc, reader, certSHA256, certSHA1, nil
}

// Probe performs a throwaway TCP+TLS+SSTP handshake against the configured server and returns RTT in ms, or -1.
func Probe(configJSON string) int64 {
	cfg, err := parseAndNormalizeConfig(configJSON)
	if err != nil {
		return -1
	}
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	start := time.Now()
	_, tc, br, _, _, err := dialSSTPTransport(ctx, cfg)
	if err != nil {
		return -1
	}
	defer tc.Close()

	_ = tc.SetDeadline(time.Now().Add(5 * time.Second))
	if _, err := tc.Write(buildCallConnectRequest()); err != nil {
		return -1
	}
	for {
		isCtrl, payload, err := readPacket(br)
		if err != nil {
			return -1
		}
		if !isCtrl {
			continue
		}
		msgType, _, err := parseControlPacket(payload)
		if err != nil {
			return -1
		}
		if msgType == msgCallConnectAck {
			_, _ = tc.Write(buildSimpleControl(msgCallAbort))
			ms := time.Since(start).Milliseconds()
			if ms < 1 {
				ms = 1
			}
			return ms
		}
		if msgType == msgCallConnectNack || msgType == msgCallAbort || msgType == msgCallDisconnect {
			return -1
		}
	}
}

func Start(configJSON, listenAddr string) error {
	cfg, err := parseAndNormalizeConfig(configJSON)
	if err != nil {
		return err
	}
	globalMu.Lock()
	if activeSess != nil {
		old := activeSess
		activeSess = nil
		globalRunning.Store(false)
		globalMu.Unlock()
		old.close()
	} else {
		globalMu.Unlock()
	}

	sess, err := startSession(cfg, listenAddr)
	if err != nil {
		return err
	}

	globalMu.Lock()
	activeSess = sess
	globalRunning.Store(true)
	globalMu.Unlock()
	return nil
}

func Stop() {
	globalMu.Lock()
	s := activeSess
	activeSess = nil
	globalRunning.Store(false)
	globalMu.Unlock()
	if s != nil {
		s.close()
	}
}

func IsRunning() bool {
	return globalRunning.Load()
}

// ProtectSockets re-protects the underlying SSTP TCP socket after Android VPN TUN establishment.
func ProtectSockets() {
	globalMu.Lock()
	s := activeSess
	globalMu.Unlock()
	if s == nil {
		return
	}
	s.protectSocket()
}

// --- SSTP session + gVisor IPv4 netstack ---

type sstpSession struct {
	cfg        Config
	rawConn    net.Conn
	tlsConn    *tls.Conn
	br         *bufio.Reader
	certSHA256 [32]byte
	certSHA1   [20]byte

	writeMu sync.Mutex

	cryptoMu    sync.Mutex
	hashBitmask byte
	nonce       [32]byte

	ppp *pppSession

	ipStack  *stack.Stack
	endpoint *sstpLinkEndpoint
	localIP  netip.Addr
	dns1     netip.Addr
	dns2     netip.Addr

	listener net.Listener

	dnsMu    sync.Mutex
	dnsCache map[string]dnsCacheEntry

	readyOnce sync.Once
	readyCh   chan error

	closeOnce sync.Once
	done      chan struct{}
}

type dnsCacheEntry struct {
	ip  netip.Addr
	exp time.Time
}

func startSession(cfg Config, listenAddr string) (*sstpSession, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 18*time.Second)
	defer cancel()

	logf("connecting to SSTP %s:%d (sni=%s, insecure=%v)", cfg.Server, cfg.Port, cfg.SNI, cfg.AllowInsecure)
	rc, tc, br, c256, c1, err := dialSSTPTransport(ctx, cfg)
	if err != nil {
		return nil, err
	}

	ln, err := net.Listen("tcp", listenAddr)
	if err != nil {
		_ = tc.Close()
		return nil, fmt.Errorf("sstp listen %s: %w", listenAddr, err)
	}

	s := &sstpSession{
		cfg:        cfg,
		rawConn:    rc,
		tlsConn:    tc,
		br:         br,
		certSHA256: c256,
		certSHA1:   c1,
		listener:   ln,
		dnsCache:   make(map[string]dnsCacheEntry),
		readyCh:    make(chan error, 1),
		done:       make(chan struct{}),
	}

	s.ppp = newPPPSession(
		cfg.Username,
		cfg.Password,
		s.sendPPPFrame,
		logf,
		s.onHLAK,
		s.onIPCPUp,
		func(perr error) { s.failReady(perr) },
	)

	go s.readLoop()

	if err := s.writeRaw(buildCallConnectRequest()); err != nil {
		s.close()
		return nil, fmt.Errorf("sstp send CallConnectRequest: %w", err)
	}

	select {
	case err := <-s.readyCh:
		if err != nil {
			s.close()
			return nil, err
		}
	case <-time.After(18 * time.Second):
		s.close()
		return nil, errors.New("sstp: handshake timeout waiting for PPP/IPCP")
	case <-s.done:
		s.close()
		return nil, errors.New("sstp: connection closed during handshake")
	}

	go s.keepaliveLoop()
	go serveSocks(ln, s, logf)
	logf("SSTP tunnel ready: localIP=%s dns=%s socks=%s", s.localIP, s.dns1, listenAddr)
	return s, nil
}

func (s *sstpSession) failReady(err error) {
	if err == nil {
		return
	}
	s.readyOnce.Do(func() {
		s.readyCh <- err
	})
}

func (s *sstpSession) protectSocket() {
	prot := currentProtector()
	if prot == nil || isLoopbackHost(s.cfg.Server) {
		return
	}
	sc, ok := s.rawConn.(syscall.Conn)
	if !ok {
		return
	}
	rc, err := sc.SyscallConn()
	if err != nil {
		return
	}
	_ = rc.Control(func(fd uintptr) {
		res := prot.Protect(int(fd))
		logf("protectSocket: fd=%d ok=%v", fd, res)
	})
}

func (s *sstpSession) writeRaw(pkt []byte) error {
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	_ = s.tlsConn.SetWriteDeadline(time.Now().Add(15 * time.Second))
	_, err := s.tlsConn.Write(pkt)
	_ = s.tlsConn.SetWriteDeadline(time.Time{})
	return err
}

func (s *sstpSession) sendPPPFrame(proto uint16, payload []byte) error {
	frame := wrapPPPFrame(proto, payload)
	pkt, err := buildPacket(false, frame)
	if err != nil {
		return err
	}
	return s.writeRaw(pkt)
}

func (s *sstpSession) onHLAK(hlak [32]byte) {
	s.cryptoMu.Lock()
	bm := s.hashBitmask
	nonce := s.nonce
	s.cryptoMu.Unlock()
	if bm == 0 {
		bm = hashProtoSHA256
	}
	pkt := buildCallConnected(bm, nonce, s.certSHA256, s.certSHA1, hlak)
	if err := s.writeRaw(pkt); err != nil {
		logf("sstp: write CALL_CONNECTED failed: %v", err)
		return
	}
	logf("sstp: sent CALL_CONNECTED (crypto binding hashMask=0x%02x)", bm)
}

func (s *sstpSession) onIPCPUp(localIP, dns1, dns2 netip.Addr) {
	st, ep, err := newIPv4Netstack(localIP, s)
	if err != nil {
		s.failReady(err)
		return
	}
	s.ipStack = st
	s.endpoint = ep
	s.localIP = localIP
	s.dns1 = dns1
	s.dns2 = dns2
	s.readyOnce.Do(func() {
		s.readyCh <- nil
	})
}

func (s *sstpSession) readLoop() {
	defer s.close()
	for {
		isCtrl, payload, err := readPacket(s.br)
		if err != nil {
			s.failReady(fmt.Errorf("sstp read: %w", err))
			return
		}
		if isCtrl {
			msgType, attrs, perr := parseControlPacket(payload)
			if perr != nil {
				logf("sstp: bad control packet: %v", perr)
				continue
			}
			switch msgType {
			case msgCallConnectAck:
				for _, a := range attrs {
					if a.id == attrCryptoBindingReq {
						if bm, nonce, aerr := parseCryptoBindingReq(a.val); aerr == nil {
							s.cryptoMu.Lock()
							s.hashBitmask = bm
							s.nonce = nonce
							s.cryptoMu.Unlock()
						}
					}
				}
				logf("sstp: CallConnectAck received, starting PPP")
				if perr := s.ppp.start(); perr != nil {
					s.failReady(perr)
					return
				}
			case msgCallConnectNack:
				s.failReady(errors.New("sstp: server sent CALL_CONNECT_NACK"))
				return
			case msgCallAbort:
				s.failReady(errors.New("sstp: server sent CALL_ABORT"))
				return
			case msgCallDisconnect:
				_ = s.writeRaw(buildSimpleControl(msgCallDisconnectAck))
				s.failReady(errors.New("sstp: server sent CALL_DISCONNECT"))
				return
			case msgEchoRequest:
				_ = s.writeRaw(buildSimpleControl(msgEchoResponse))
			case msgEchoResponse:
			}
			continue
		}

		proto, pppPayload, ok := unwrapPPPFrame(payload)
		if !ok {
			continue
		}
		isIPv4, perr := s.ppp.handleFrame(proto, pppPayload)
		if perr != nil {
			logf("ppp error: %v", perr)
			s.failReady(perr)
			return
		}
		if isIPv4 && s.endpoint != nil {
			s.endpoint.deliverIPv4(pppPayload)
		}
	}
}

func (s *sstpSession) keepaliveLoop() {
	t := time.NewTicker(25 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-s.done:
			return
		case <-t.C:
			if err := s.writeRaw(buildSimpleControl(msgEchoRequest)); err != nil {
				return
			}
		}
	}
}

func (s *sstpSession) close() {
	s.closeOnce.Do(func() {
		close(s.done)
		globalMu.Lock()
		if activeSess == s {
			activeSess = nil
			globalRunning.Store(false)
		}
		globalMu.Unlock()

		if s.listener != nil {
			_ = s.listener.Close()
		}
		if s.tlsConn != nil {
			_, _ = s.tlsConn.Write(buildSimpleControl(msgCallDisconnect))
			_ = s.tlsConn.Close()
		}
		if s.ipStack != nil {
			s.ipStack.Close()
			for _, ep := range s.ipStack.CleanupEndpoints() {
				ep.Abort()
			}
			s.ipStack.Wait()
		}
	})
}

// --- socksDialer implementation ---

func (s *sstpSession) DialTCP(_ context.Context, ip netip.Addr, port uint16) (net.Conn, error) {
	if s.ipStack == nil {
		return nil, errors.New("sstp: stack not ready")
	}
	b := ip.As4()
	remote := tcpip.FullAddress{
		NIC:  sstpNIC,
		Addr: tcpip.AddrFrom4(b),
		Port: port,
	}
	return gonet.DialTCP(s.ipStack, remote, header.IPv4ProtocolNumber)
}

func (s *sstpSession) DialUDP(remoteIP netip.Addr, remotePort uint16) (net.Conn, error) {
	if s.ipStack == nil {
		return nil, errors.New("sstp: stack not ready")
	}
	lb := s.localIP.As4()
	rb := remoteIP.As4()
	laddr := tcpip.FullAddress{
		NIC:  sstpNIC,
		Addr: tcpip.AddrFrom4(lb),
	}
	raddr := tcpip.FullAddress{
		NIC:  sstpNIC,
		Addr: tcpip.AddrFrom4(rb),
		Port: remotePort,
	}
	return gonet.DialUDP(s.ipStack, &laddr, &raddr, header.IPv4ProtocolNumber)
}

func (s *sstpSession) ResolveIPv4(ctx context.Context, host string) (netip.Addr, error) {
	now := time.Now()
	s.dnsMu.Lock()
	if e, ok := s.dnsCache[host]; ok && now.Before(e.exp) {
		s.dnsMu.Unlock()
		return e.ip, nil
	}
	s.dnsMu.Unlock()

	var resolvers []netip.Addr
	if s.dns1.IsValid() && !s.dns1.IsUnspecified() && s.dns1.Is4() {
		resolvers = append(resolvers, s.dns1)
	}
	if s.dns2.IsValid() && !s.dns2.IsUnspecified() && s.dns2.Is4() && s.dns2 != s.dns1 {
		resolvers = append(resolvers, s.dns2)
	}
	resolvers = append(resolvers, netip.MustParseAddr("1.1.1.1"), netip.MustParseAddr("8.8.8.8"))

	var lastErr error
	for _, dnsIP := range resolvers {
		if ctx.Err() != nil {
			break
		}
		ip, err := s.queryARecord(dnsIP, host)
		if err == nil && ip.IsValid() {
			s.dnsMu.Lock()
			s.dnsCache[host] = dnsCacheEntry{ip: ip, exp: time.Now().Add(60 * time.Second)}
			s.dnsMu.Unlock()
			return ip, nil
		}
		lastErr = err
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("sstp dns: failed to resolve %s", host)
	}
	return netip.Addr{}, lastErr
}

func (s *sstpSession) queryARecord(dnsIP netip.Addr, host string) (netip.Addr, error) {
	c, err := s.DialUDP(dnsIP, 53)
	if err != nil {
		return netip.Addr{}, err
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(3 * time.Second))

	txID := uint16(time.Now().UnixNano())
	q := buildDNSAQuery(txID, host)
	if _, err := c.Write(q); err != nil {
		return netip.Addr{}, err
	}
	resp := make([]byte, 1500)
	n, err := c.Read(resp)
	if err != nil {
		return netip.Addr{}, err
	}
	return parseDNSAResponse(txID, resp[:n])
}

func buildDNSAQuery(txID uint16, host string) []byte {
	var b []byte
	hdr := make([]byte, 12)
	binary.BigEndian.PutUint16(hdr[0:2], txID)
	binary.BigEndian.PutUint16(hdr[2:4], 0x0100) // RD=1
	binary.BigEndian.PutUint16(hdr[4:6], 1)      // QDCOUNT=1
	b = append(b, hdr...)
	for _, lbl := range strings.Split(strings.TrimSuffix(host, "."), ".") {
		if len(lbl) == 0 || len(lbl) > 63 {
			continue
		}
		b = append(b, byte(len(lbl)))
		b = append(b, []byte(lbl)...)
	}
	b = append(b, 0x00)
	b = append(b, 0x00, 0x01, 0x00, 0x01) // QTYPE=A, QCLASS=IN
	return b
}

func parseDNSAResponse(txID uint16, msg []byte) (netip.Addr, error) {
	if len(msg) < 12 || binary.BigEndian.Uint16(msg[0:2]) != txID {
		return netip.Addr{}, errors.New("dns: bad txid")
	}
	qd := int(binary.BigEndian.Uint16(msg[4:6]))
	an := int(binary.BigEndian.Uint16(msg[6:8]))
	off := 12
	skipName := func(o int) int {
		for o < len(msg) {
			l := int(msg[o])
			if l == 0 {
				return o + 1
			}
			if l&0xC0 == 0xC0 {
				return o + 2
			}
			o += 1 + l
		}
		return len(msg)
	}
	for i := 0; i < qd; i++ {
		off = skipName(off) + 4
		if off > len(msg) {
			return netip.Addr{}, errors.New("dns: truncated question")
		}
	}
	for i := 0; i < an; i++ {
		off = skipName(off)
		if off+10 > len(msg) {
			break
		}
		rtype := binary.BigEndian.Uint16(msg[off : off+2])
		rdlen := int(binary.BigEndian.Uint16(msg[off+8 : off+10]))
		off += 10
		if off+rdlen > len(msg) {
			break
		}
		if rtype == 1 && rdlen == 4 {
			return netip.AddrFrom4([4]byte(msg[off : off+4])), nil
		}
		off += rdlen
	}
	return netip.Addr{}, errors.New("dns: no A record")
}

// --- Minimal gVisor LinkEndpoint bridging directly to PPP IPv4 ---

type sstpLinkEndpoint struct {
	sess             *sstpSession
	mtu              atomic.Uint32
	dispatcherAccess sync.RWMutex
	dispatcher       stack.NetworkDispatcher
}

func newIPv4Netstack(localIP netip.Addr, sess *sstpSession) (*stack.Stack, *sstpLinkEndpoint, error) {
	st := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	ep := &sstpLinkEndpoint{sess: sess}
	ep.mtu.Store(1400)
	if err := st.CreateNICWithOptions(sstpNIC, ep, stack.NICOptions{}); err != nil {
		st.Close()
		return nil, nil, fmt.Errorf("gvisor CreateNIC: %s", err.String())
	}
	pa := tcpip.ProtocolAddress{
		Protocol: ipv4.ProtocolNumber,
		AddressWithPrefix: tcpip.AddressWithPrefix{
			Address:   tcpip.AddrFrom4(localIP.As4()),
			PrefixLen: 32,
		},
	}
	if err := st.AddProtocolAddress(sstpNIC, pa, stack.AddressProperties{}); err != nil {
		st.Close()
		return nil, nil, fmt.Errorf("gvisor AddProtocolAddress: %s", err.String())
	}
	st.SetRouteTable([]tcpip.Route{
		{
			Destination: header.IPv4EmptySubnet,
			NIC:         sstpNIC,
		},
	})
	return st, ep, nil
}

func (e *sstpLinkEndpoint) deliverIPv4(pkt []byte) {
	if len(pkt) < header.IPv4MinimumSize || header.IPVersion(pkt) != header.IPv4Version {
		return
	}
	e.dispatcherAccess.RLock()
	d := e.dispatcher
	e.dispatcherAccess.RUnlock()
	if d == nil {
		return
	}
	pb := stack.NewPacketBuffer(stack.PacketBufferOptions{
		Payload: buffer.MakeWithData(pkt),
	})
	d.DeliverNetworkPacket(ipv4.ProtocolNumber, pb)
	pb.DecRef()
}

func (e *sstpLinkEndpoint) MTU() uint32                                { return e.mtu.Load() }
func (e *sstpLinkEndpoint) SetMTU(mtu uint32)                          { e.mtu.Store(mtu) }
func (e *sstpLinkEndpoint) MaxHeaderLength() uint16                    { return 0 }
func (e *sstpLinkEndpoint) LinkAddress() tcpip.LinkAddress             { return "" }
func (e *sstpLinkEndpoint) SetLinkAddress(tcpip.LinkAddress)           {}
func (e *sstpLinkEndpoint) Capabilities() stack.LinkEndpointCapabilities { return stack.CapabilityRXChecksumOffload }
func (e *sstpLinkEndpoint) Wait()                                      {}
func (e *sstpLinkEndpoint) ARPHardwareType() header.ARPHardwareType    { return header.ARPHardwareNone }
func (e *sstpLinkEndpoint) AddHeader(*stack.PacketBuffer)              {}
func (e *sstpLinkEndpoint) ParseHeader(*stack.PacketBuffer) bool       { return true }
func (e *sstpLinkEndpoint) Close()                                     {}
func (e *sstpLinkEndpoint) SetOnCloseAction(func())                    {}

func (e *sstpLinkEndpoint) Attach(dispatcher stack.NetworkDispatcher) {
	e.dispatcherAccess.Lock()
	e.dispatcher = dispatcher
	e.dispatcherAccess.Unlock()
}

func (e *sstpLinkEndpoint) IsAttached() bool {
	e.dispatcherAccess.RLock()
	defer e.dispatcherAccess.RUnlock()
	return e.dispatcher != nil
}

func (e *sstpLinkEndpoint) WritePackets(list stack.PacketBufferList) (int, tcpip.Error) {
	sent := 0
	for _, pb := range list.AsSlice() {
		slices := pb.AsSlices()
		total := 0
		for _, sl := range slices {
			total += len(sl)
		}
		if total == 0 {
			sent++
			continue
		}
		buf := make([]byte, total)
		off := 0
		for _, sl := range slices {
			copy(buf[off:], sl)
			off += len(sl)
		}
		if err := e.sess.sendPPPFrame(pppProtoIPv4, buf); err != nil {
			return sent, &tcpip.ErrClosedForSend{}
		}
		sent++
	}
	return sent, nil
}
