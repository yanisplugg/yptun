package sstp

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

type udpTargetSession struct {
	conn       net.Conn
	lastClient atomic.Pointer[net.UDPAddr]
}

type socksDialer interface {
	DialTCP(ctx context.Context, ip netip.Addr, port uint16) (net.Conn, error)
	DialUDP(remoteIP netip.Addr, remotePort uint16) (net.Conn, error)
	ResolveIPv4(ctx context.Context, host string) (netip.Addr, error)
}

func serveSocks(ln net.Listener, d socksDialer, logf func(string, ...any)) {
	for {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		go handleSocks(c, d, logf)
	}
}

func handleSocks(client net.Conn, d socksDialer, logf func(string, ...any)) {
	defer client.Close()
	_ = client.SetDeadline(time.Now().Add(30 * time.Second))

	br := make([]byte, 2)
	if _, err := io.ReadFull(client, br); err != nil || br[0] != 0x05 {
		return
	}
	methods := make([]byte, int(br[1]))
	if _, err := io.ReadFull(client, methods); err != nil {
		return
	}
	if _, err := client.Write([]byte{0x05, 0x00}); err != nil {
		return
	}

	head := make([]byte, 4)
	if _, err := io.ReadFull(client, head); err != nil || head[0] != 0x05 {
		return
	}
	host, err := readSocksAddr(client, head[3])
	if err != nil {
		return
	}
	portBuf := make([]byte, 2)
	if _, err := io.ReadFull(client, portBuf); err != nil {
		return
	}
	port := binary.BigEndian.Uint16(portBuf)

	switch head[1] {
	case 0x01: // CONNECT
		socksTCPConnect(client, d, host, port, logf)
	case 0x03: // UDP ASSOCIATE
		socksUDPAssociate(client, d)
	default:
		_ = writeSocksReply(client, 0x07)
	}
}

func resolveAddrForTunnel(ctx context.Context, d socksDialer, host string) (netip.Addr, error) {
	if addr, err := netip.ParseAddr(host); err == nil {
		addr = addr.Unmap()
		if addr.Is6() {
			return netip.Addr{}, errors.New("sstp: IPv6 destination unsupported on IPv4 tunnel")
		}
		return addr, nil
	}
	return d.ResolveIPv4(ctx, host)
}

func socksTCPConnect(client net.Conn, d socksDialer, host string, port uint16, logf func(string, ...any)) {
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	ip, err := resolveAddrForTunnel(ctx, d, host)
	if err != nil {
		logf("socks resolve %s:%d failed: %v", host, port, err)
		_ = writeSocksReply(client, 0x04)
		return
	}
	remote, err := d.DialTCP(ctx, ip, port)
	if err != nil {
		logf("socks connect %s (%s:%d) failed: %v", host, ip, port, err)
		_ = writeSocksReply(client, 0x05)
		return
	}
	defer remote.Close()
	if err := writeSocksReply(client, 0x00); err != nil {
		return
	}
	_ = client.SetDeadline(time.Time{})
	pipe(client, remote)
}

func socksUDPAssociate(client net.Conn, d socksDialer) {
	relay, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		_ = writeSocksReply(client, 0x01)
		return
	}
	defer relay.Close()

	bound := relay.LocalAddr().(*net.UDPAddr)
	rep := []byte{0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0}
	binary.BigEndian.PutUint16(rep[8:], uint16(bound.Port))
	if _, err := client.Write(rep); err != nil {
		return
	}
	_ = client.SetDeadline(time.Time{})

	var connsMu sync.Mutex
	conns := make(map[string]*udpTargetSession)
	defer func() {
		connsMu.Lock()
		for _, s := range conns {
			_ = s.conn.Close()
		}
		conns = make(map[string]*udpTargetSession)
		connsMu.Unlock()
	}()

	go func() {
		_, _ = io.Copy(io.Discard, client)
		_ = relay.Close()
	}()

	buf := make([]byte, 64*1024)
	for {
		n, from, err := relay.ReadFromUDP(buf)
		if err != nil {
			return
		}
		dstHost, dstPort, payload, ok := parseUDPRequest(buf[:n])
		if !ok {
			continue
		}
		target := net.JoinHostPort(dstHost, strconv.Itoa(dstPort))

		connsMu.Lock()
		sess := conns[target]
		if sess == nil {
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			ip, rerr := resolveAddrForTunnel(ctx, d, dstHost)
			cancel()
			if rerr != nil {
				connsMu.Unlock()
				continue
			}
			rc, derr := d.DialUDP(ip, uint16(dstPort))
			if derr != nil {
				connsMu.Unlock()
				continue
			}
			sess = &udpTargetSession{conn: rc}
			sess.lastClient.Store(from)
			conns[target] = sess
			go udpReturn(relay, sess, dstHost, dstPort, func() {
				connsMu.Lock()
				if conns[target] == sess {
					delete(conns, target)
				}
				connsMu.Unlock()
				_ = rc.Close()
			})
		} else {
			sess.lastClient.Store(from)
		}
		connsMu.Unlock()

		_, _ = sess.conn.Write(payload)
	}
}

func udpReturn(relay *net.UDPConn, sess *udpTargetSession, host string, port int, cleanup func()) {
	defer cleanup()
	buf := make([]byte, 64*1024)
	for {
		_ = sess.conn.SetReadDeadline(time.Now().Add(60 * time.Second))
		n, err := sess.conn.Read(buf)
		if err != nil {
			return
		}
		client := sess.lastClient.Load()
		if client == nil {
			continue
		}
		out := buildUDPReply(host, port, buf[:n])
		if _, err := relay.WriteToUDP(out, client); err != nil {
			return
		}
	}
}

func readSocksAddr(r io.Reader, atyp byte) (string, error) {
	switch atyp {
	case 0x01:
		b := make([]byte, 4)
		if _, err := io.ReadFull(r, b); err != nil {
			return "", err
		}
		return net.IP(b).String(), nil
	case 0x04:
		b := make([]byte, 16)
		if _, err := io.ReadFull(r, b); err != nil {
			return "", err
		}
		return net.IP(b).String(), nil
	case 0x03:
		l := make([]byte, 1)
		if _, err := io.ReadFull(r, l); err != nil {
			return "", err
		}
		b := make([]byte, int(l[0]))
		if _, err := io.ReadFull(r, b); err != nil {
			return "", err
		}
		return string(b), nil
	}
	return "", errors.New("bad atyp")
}

func parseUDPRequest(p []byte) (host string, port int, data []byte, ok bool) {
	if len(p) < 5 || p[2] != 0x00 {
		return "", 0, nil, false
	}
	off := 4
	switch p[3] {
	case 0x01:
		if len(p) < off+4+2 {
			return "", 0, nil, false
		}
		host = net.IP(p[off : off+4]).String()
		off += 4
	case 0x04:
		if len(p) < off+16+2 {
			return "", 0, nil, false
		}
		host = net.IP(p[off : off+16]).String()
		off += 16
	case 0x03:
		if len(p) < off+1 {
			return "", 0, nil, false
		}
		l := int(p[off])
		off++
		if len(p) < off+l+2 {
			return "", 0, nil, false
		}
		host = string(p[off : off+l])
		off += l
	default:
		return "", 0, nil, false
	}
	port = int(binary.BigEndian.Uint16(p[off : off+2]))
	off += 2
	return host, port, p[off:], true
}

func buildUDPReply(host string, port int, data []byte) []byte {
	var addr []byte
	if ip, err := netip.ParseAddr(host); err == nil && ip.Is4() {
		b := ip.As4()
		addr = append([]byte{0x01}, b[:]...)
	} else if err == nil && ip.Is6() {
		b := ip.As16()
		addr = append([]byte{0x04}, b[:]...)
	} else {
		addr = append([]byte{0x03, byte(len(host))}, []byte(host)...)
	}
	out := []byte{0x00, 0x00, 0x00}
	out = append(out, addr...)
	p := make([]byte, 2)
	binary.BigEndian.PutUint16(p, uint16(port))
	out = append(out, p...)
	return append(out, data...)
}

func writeSocksReply(c net.Conn, rep byte) error {
	_, err := c.Write([]byte{0x05, rep, 0x00, 0x01, 0, 0, 0, 0, 0, 0})
	return err
}

func pipe(a, b net.Conn) {
	var done atomic.Bool
	var wg sync.WaitGroup
	wg.Add(2)

	closeBoth := func() {
		_ = a.Close()
		_ = b.Close()
	}

	cp := func(dst, src net.Conn) {
		defer wg.Done()
		_, err := io.Copy(dst, src)
		if err != nil {
			closeBoth()
			return
		}
		if cw, ok := dst.(interface{ CloseWrite() error }); ok {
			if err := cw.CloseWrite(); err != nil {
				closeBoth()
				return
			}
		} else {
			closeBoth()
			return
		}
		if done.Swap(true) {
			closeBoth()
		}
	}

	go cp(a, b)
	go cp(b, a)
	wg.Wait()
}
