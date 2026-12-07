package netutil

import (
	"context"
	"net"
	"sync/atomic"
	"syscall"
	"time"
)

// LOCAL ADDITION (olcvpn-client / YPtun).
//
// On Android every socket a VPN app opens is routed back INTO its own TUN unless VpnService.protect()
// is called on the raw fd. On Windows/Linux desktop, outbound sockets bypass the TUN by binding to
// the active physical interface index via IP_UNICAST_IF / SO_BINDTODEVICE. Both apply BEFORE
// connect()/bind() inside a net.Dialer Control hook.
var (
	protectFD   atomic.Pointer[func(fd int) bool]
	bindIfIndex atomic.Uint32
)

// SetProtectFD installs the platform socket protector. Pass nil to remove it.
func SetProtectFD(protect func(fd int) bool) {
	if protect == nil {
		protectFD.Store(nil)
		return
	}
	fn := protect
	protectFD.Store(&fn)
}

// SetBindInterface sets the desktop physical interface index for TUN bypass (0 = disabled).
func SetBindInterface(index uint32) {
	bindIfIndex.Store(index)
}

// ProtectRaw protects the socket behind rc with the installed protector, if any.
func ProtectRaw(rc syscall.RawConn) {
	if p := protectFD.Load(); p != nil && *p != nil {
		fn := *p
		_ = rc.Control(func(fd uintptr) { fn(int(fd)) })
	}
}

// ProtectAndBindRaw applies Android VpnService.protect (when installed) and desktop physical
// interface binding (when set and address is a non-loopback IPv4 destination).
func ProtectAndBindRaw(_, address string, rc syscall.RawConn) error {
	ProtectRaw(rc)

	idx := bindIfIndex.Load()
	if idx == 0 || !shouldBindAddress(address) {
		return nil
	}
	return bindSocketToInterface(rc, idx)
}

func shouldBindAddress(address string) bool {
	if address == "" {
		return false
	}
	host, _, err := net.SplitHostPort(address)
	if err != nil {
		host = address
	}
	ip := net.ParseIP(host)
	if ip == nil || ip.To4() == nil || ip.IsLoopback() || ip.IsUnspecified() {
		return false
	}
	return true
}

// Control returns a net.Dialer / net.ListenConfig Control hook enforcing socket protection and
// physical interface binding.
func Control(network, address string, rc syscall.RawConn) error {
	return ProtectAndBindRaw(network, address, rc)
}

// NewProtectedDialer returns a net.Dialer whose sockets bypass Android/desktop TUN interfaces,
// including hostname lookups (for DoT/DoH resolvers) via public DNS when protection/binding is active.
func NewProtectedDialer(timeout time.Duration) *net.Dialer {
	d := &net.Dialer{
		Timeout: timeout,
		Control: Control,
	}
	d.Resolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			bootstrapDialer := &net.Dialer{
				Timeout: 3 * time.Second,
				Control: Control,
			}
			conn, err := bootstrapDialer.DialContext(ctx, network, "1.1.1.1:53")
			if err == nil {
				return conn, nil
			}
			return bootstrapDialer.DialContext(ctx, network, "8.8.8.8:53")
		},
	}
	return d
}

// DialUDPProtected dials udp to addr, applying socket protection / interface binding first.
func DialUDPProtected(addr *net.UDPAddr) (*net.UDPConn, error) {
	if protectFD.Load() == nil && bindIfIndex.Load() == 0 {
		return net.DialUDP("udp", nil, addr)
	}

	dialer := net.Dialer{Control: Control}
	conn, err := dialer.DialContext(context.Background(), "udp", addr.String())
	if err != nil {
		return nil, err
	}
	udpConn, ok := conn.(*net.UDPConn)
	if !ok {
		conn.Close()
		return nil, net.UnknownNetworkError("udp: unexpected connection type")
	}
	return udpConn, nil
}
