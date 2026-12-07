// Package xraybridge is a minimal gomobile-friendly wrapper around xray-core, so the app can
// run Xray as a userspace proxy (SOCKS inbound + outbound) alongside sing-box and olcrtc in a
// single shared Go runtime. Android socket protection is done via RegisterDialerController,
// mirroring how v2rayNG keeps Xray traffic off the VPN tun.
package xraybridge

import (
	"bytes"
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptrace"
	"os"
	"sync"
	"syscall"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/main/distro/all" // register all protocols/transports (vless, xhttp, reality, ...)
	"github.com/xtls/xray-core/transport/internet"
)

// Protector protects a socket fd from the VPN (implemented in Kotlin via VpnService.protect).
type Protector interface {
	Protect(fd int) bool
}

var (
	mu          sync.Mutex
	instance    *core.Instance
	protectorMu sync.Mutex
	protector   Protector
	dialerOnce  sync.Once
)

func isLoopback(address string) bool {
	host, _, err := net.SplitHostPort(address)
	if err != nil {
		host = address
	}
	if host == "localhost" {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

// SetProtector installs a dialer controller that protects every outbound socket Xray opens.
// Loopback connections (e.g. 127.0.0.1:18080 to awgproxy/WARP, or local cascade relays) are
// exempted: calling VpnService.protect() on Android binds/marks the socket to the underlying
// physical network, which breaks loopback routing (ENETUNREACH / ECONNREFUSED).
// Must be called before Start. Passing nil clears it.
func SetProtector(p Protector) {
	protectorMu.Lock()
	protector = p
	protectorMu.Unlock()

	dialerOnce.Do(func() {
		internet.RegisterDialerController(func(network, address string, conn syscall.RawConn) error {
			if isLoopback(address) {
				return nil
			}
			protectorMu.Lock()
			prot := protector
			protectorMu.Unlock()
			if prot == nil {
				return nil
			}
			return conn.Control(func(fd uintptr) {
				defer func() { _ = recover() }()
				if fd > 0 && fd <= 65535 {
					prot.Protect(int(fd))
				}
			})
		})
	})
}

// SetAssetPath points xray-core at the directory holding geoip.dat / geosite.dat so geosite:/geoip:
// routing selectors resolve. xray reads the "xray.location.asset" env flag when loading geodata, so
// this must be called before Start (it is process-global; harmless to set repeatedly). Empty clears it.
func SetAssetPath(dir string) {
	if dir == "" {
		_ = os.Unsetenv("xray.location.asset")
		return
	}
	_ = os.Setenv("xray.location.asset", dir)
}

// Version returns the embedded xray-core version (e.g. "25.3.27"), for display in the app.
func Version() string {
	return core.Version()
}

// MeasureDelay spins up a THROWAWAY xray instance from [configJSON], fetches [url] (with HTTP
// [method], "GET"/"HEAD") THROUGH that instance's proxy outbound, and returns the round-trip in
// milliseconds — or -1 on any failure. This is the per-server "real delay" probe (à la v2rayNG /
// Happ): it needs no system VPN/TUN and is independent of the main running instance, so the server
// list can be pinged through the proxy while disconnected.
func MeasureDelay(configJSON, url, method string, timeoutMs int) (result int64) {
	// Frequent/parallel pings spin up and tear down many throwaway instances; xray-core can panic
	// on teardown ("send on closed channel") when a background goroutine writes after Close. Recover
	// so a single probe failing never aborts the whole process (the user-visible app crash).
	defer func() {
		if r := recover(); r != nil {
			result = -1
		}
	}()

	configJSON = SanitizeGeoSelectors(configJSON)
	config, err := serial.LoadJSONConfig(bytes.NewReader([]byte(configJSON)))
	if err != nil {
		return -1
	}
	inst, err := core.New(config)
	if err != nil {
		return -1
	}
	if err := inst.Start(); err != nil {
		return -1
	}
	defer func() {
		// Let in-flight connections drain a touch before teardown, then close defensively (the close
		// itself can panic on the xray-core race) without taking the process down.
		defer func() { _ = recover() }()
		time.Sleep(50 * time.Millisecond)
		_ = inst.Close()
	}()

	timeout := time.Duration(timeoutMs) * time.Millisecond
	if timeout <= 0 {
		timeout = 10 * time.Second
	}
	client := &http.Client{
		Timeout: timeout,
		// A ping URL redirect would measure another host (and possibly another connection), not this
		// proxy path. Match Xray's observatory and stop at the first response.
		CheckRedirect: func(_ *http.Request, _ []*http.Request) error { return http.ErrUseLastResponse },
		Transport: &http.Transport{
			DisableKeepAlives: true,
			// Dial every connection THROUGH the test instance (its default/proxy outbound).
			DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
				dest, derr := xnet.ParseDestination(network + ":" + addr)
				if derr != nil {
					return nil, derr
				}
				return core.Dial(ctx, inst, dest)
			},
		},
	}
	if method == "" {
		method = "HEAD"
	}
	req, err := http.NewRequest(method, url, nil)
	if err != nil {
		return -1
	}
	req.Header.Set("User-Agent", "olcbox-ping")
	delay, err := measureHTTPResponseDelay(client, req)
	if err != nil {
		return -1
	}
	return delay.Milliseconds()
}

// measureHTTPResponseDelay measures the HTTP leg, not creation of the proxy tunnel underneath it.
// http.Client.Do includes DialContext (VLESS/Reality/XHTTP connection establishment and TLS), which
// made a healthy server look hundreds or thousands of milliseconds slower on every GET/HEAD probe.
// GotConn fires only after a usable connection exists; GotFirstResponseByte is the end-to-end request
// response point. The full request duration remains a safe fallback for unusual RoundTrippers that do
// not emit httptrace callbacks.
func measureHTTPResponseDelay(client *http.Client, req *http.Request) (time.Duration, error) {
	var timingMu sync.Mutex
	var connectedAt time.Time
	var firstByteAt time.Time
	trace := &httptrace.ClientTrace{
		GotConn: func(_ httptrace.GotConnInfo) {
			timingMu.Lock()
			connectedAt = time.Now()
			timingMu.Unlock()
		},
		GotFirstResponseByte: func() {
			timingMu.Lock()
			firstByteAt = time.Now()
			timingMu.Unlock()
		},
	}
	requestStartedAt := time.Now()
	resp, err := client.Do(req.WithContext(httptrace.WithClientTrace(req.Context(), trace)))
	if err != nil {
		return 0, err
	}
	_ = resp.Body.Close()
	requestFinishedAt := time.Now()

	timingMu.Lock()
	start := connectedAt
	end := firstByteAt
	timingMu.Unlock()
	if start.IsZero() {
		start = requestStartedAt
	}
	if end.IsZero() {
		end = requestFinishedAt
	}
	if end.Before(start) {
		return 0, nil
	}
	return end.Sub(start), nil
}

// Start launches Xray with the given JSON config. Returns an error if already running or invalid.
func Start(configJSON string) error {
	mu.Lock()
	defer mu.Unlock()
	if instance != nil {
		return errors.New("xray already running")
	}
	configJSON = SanitizeGeoSelectors(configJSON)
	config, err := serial.LoadJSONConfig(bytes.NewReader([]byte(configJSON)))
	if err != nil {
		return err
	}
	inst, err := core.New(config)
	if err != nil {
		return err
	}
	if err := inst.Start(); err != nil {
		return err
	}
	instance = inst
	return nil
}

// Stop gracefully stops Xray.
func Stop() {
	mu.Lock()
	defer mu.Unlock()
	if instance != nil {
		_ = instance.Close()
		instance = nil
	}
}

// IsRunning reports whether an Xray instance is active.
func IsRunning() bool {
	mu.Lock()
	defer mu.Unlock()
	return instance != nil
}
