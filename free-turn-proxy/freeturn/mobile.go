// Package freeturn is a gomobile-friendly wrapper around the free-turn-proxy
// client (mirrors cmd/client/main.go). It exposes Start/Stop/IsRunning so the
// olcvpn-client Android app can raise a local WireGuard/Xray entry listener
// that tunnels to a VK TURN backend.
//
// The package is named `freeturn` (not `mobile`) on purpose: gomobile derives
// the generated Java class name from the Go package, and olcrtc already binds a
// package named `mobile` (class mobile.Mobile) into the same .aar — sharing the
// name would collide.
//
// Socket protection is NOT handled here: the Android VpnService binds the whole
// process to the upstream network (ConnectivityManager.bindProcessToNetwork)
// before Start is called, so every socket this client opens egresses outside
// the tun — same approach the app already relies on for sing-box.
package freeturn

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/samosvalishe/free-turn-proxy/internal/client/dnsdial"
	"github.com/samosvalishe/free-turn-proxy/internal/config"
	"github.com/samosvalishe/free-turn-proxy/internal/logx"
	"github.com/samosvalishe/free-turn-proxy/internal/provider"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/workspace"
	"github.com/samosvalishe/free-turn-proxy/internal/proxy/allocpace"
	"github.com/samosvalishe/free-turn-proxy/internal/proxy/tcprelay"
	"github.com/samosvalishe/free-turn-proxy/internal/proxy/udprelay"
	"github.com/samosvalishe/free-turn-proxy/internal/transport/dtlsdial"
	"github.com/samosvalishe/free-turn-proxy/internal/transport/turndial"
)

const dtlsHandshakeConcurrency = 6

// LogWriter receives log lines from the freeturn client. Implemented on the
// Kotlin side and registered via SetLogWriter.
type LogWriter interface {
	WriteLog(line string)
}

type logBridge struct{ w LogWriter }

func (b logBridge) Write(p []byte) (int, error) {
	b.w.WriteLog(string(p))
	return len(p), nil
}

//nolint:gochecknoglobals // package-level singleton mirrors olcrtc/mobile.
var (
	mu      sync.Mutex
	running atomic.Bool
	// One relay can be started (Start) or several at once (StartMulti) to front multiple freeturn
	// servers for per-connection load-balancing. Each relay has its own cancel + done; Stop cancels
	// all and waits. run() is instance-local (provider/dialers/listener), so concurrent relays don't
	// clash — the only shared state is [streams] (an aggregate readiness counter, fine for the gate).
	cancels     []context.CancelFunc
	dones       []chan struct{}
	debug       atomic.Bool
	autoCaptcha atomic.Bool

	vkSessionMu sync.Mutex
	vkCookies   string
	vkUserAgent string
	// relayStreams holds ONE live-stream counter per active relay (per freeturn server). A relay's
	// counter >0 means its VK TURN path (DTLS + TURN allocation) is up. ConnectedStreams sums them
	// (readiness gate); ActiveRelays counts how many servers are actually connected (for the
	// "N/total servers" notification). Guarded by [mu].
	relayStreams []*atomic.Int32
)

func init() { autoCaptcha.Store(true) }

// relaySpec is one freeturn server to relay through: its freeturn:// uri, the local listen address the
// WireGuard/Xray outbound dials, the VK call link(s), and the parallel TURN stream count. StartMulti
// takes a JSON array of these.
type relaySpec struct {
	URI     string `json:"uri"`
	Listen  string `json:"listenAddr"`
	VKLink  string `json:"vkLink"`
	Streams int    `json:"streams"`
}

// SetLogWriter routes the freeturn client logs (standard log package) to w.
// Pass nil to restore the default destination.
func SetLogWriter(w LogWriter) {
	if w == nil {
		log.SetOutput(io.Discard)
		return
	}
	log.SetOutput(logBridge{w: w})
}

// freeturnVersion is the vendored upstream free-turn-proxy release this client is built from.
// Bump it whenever the vendored core is updated; surfaced in the app's settings.
const freeturnVersion = "4.2.1"

// Version returns the free-turn-proxy (VK-TURN) core version for display in the app.
func Version() string { return freeturnVersion }

// SetVkSession sets logged-in VK web-session cookies and optional User-Agent for subsequent Start calls.
func SetVkSession(cookies, userAgent string) {
	vkSessionMu.Lock()
	vkCookies = strings.TrimSpace(cookies)
	vkUserAgent = strings.TrimSpace(userAgent)
	vkSessionMu.Unlock()
}

// SetDebug toggles verbose logging for subsequent Start calls.
func SetDebug(enabled bool) { debug.Store(enabled) }

// SetAutoCaptcha controls the VK proof-of-work captcha solver for subsequent Start calls.
// Disabling it falls back to the registered manual captcha presenter.
func SetAutoCaptcha(enabled bool) { autoCaptcha.Store(enabled) }

// IsRunning reports whether a freeturn client is currently active.
func IsRunning() bool { return running.Load() }

// ConnectedStreams reports the total number of live TURN relay streams across ALL relays. A value
// >0 means at least one VK TURN path is established (DTLS handshake + TURN allocation succeeded), so
// the WireGuard outbound(s) dialling the local listener(s) have a working uplink. Callers poll this
// after Start to order WireGuard bring-up behind the relay.
func ConnectedStreams() int {
	mu.Lock()
	defer mu.Unlock()
	total := 0
	for _, s := range relayStreams {
		total += int(s.Load())
	}
	return total
}

// ActiveRelays reports how many freeturn servers (relays) currently have at least one live TURN
// stream — i.e. how many of the configured servers are actually connected. Used for the
// "connected/total servers" notification when several servers are load-balanced.
func ActiveRelays() int {
	mu.Lock()
	defer mu.Unlock()
	n := 0
	for _, s := range relayStreams {
		if s.Load() > 0 {
			n++
		}
	}
	return n
}

// TotalRelays reports how many relays (freeturn servers) are in the current session.
func TotalRelays() int {
	mu.Lock()
	defer mu.Unlock()
	return len(relayStreams)
}

// Start launches the freeturn client described by uri (a freeturn://... share
// link). listenAddr is the local ip:port the client raises (WireGuard/Xray
// entry, e.g. 127.0.0.1:9000); vkLink is the VK Calls join link (per-client,
// not carried in the URI). streams is the number of parallel TURN relay streams
// (-n); pass <=0 to keep the client default (10) — more streams trade VK-call
// churn for throughput. It validates the configuration synchronously and runs
// the blocking relay loop in a background goroutine. Returns an error only for
// invalid configuration; runtime failures are logged and end the session
// (observable via IsRunning).
func Start(uri, listenAddr, vkLink string, nStreams int) error {
	b, err := json.Marshal([]relaySpec{{URI: uri, Listen: listenAddr, VKLink: vkLink, Streams: nStreams}})
	if err != nil {
		return fmt.Errorf("freeturn spec: %w", err)
	}
	return StartMulti(string(b))
}

// StartMulti launches one freeturn relay per entry in specsJson (a JSON array of relaySpec) — each
// fronting a different freeturn server on its own local listen address — and runs them concurrently
// under a shared session. With a single entry it is identical to Start. The WireGuard/Xray outbounds
// dial the per-relay listen addresses; a load-balancer spreads connections across them so the
// servers' bandwidth aggregates. Returns an error only for invalid configuration; runtime failures
// of an individual relay are logged and end that relay (observable via IsRunning/ConnectedStreams).
func StartMulti(specsJson string) error {
	mu.Lock()
	defer mu.Unlock()
	if running.Load() {
		return errors.New("freeturn already running")
	}

	var specs []relaySpec
	if err := json.Unmarshal([]byte(specsJson), &specs); err != nil {
		return fmt.Errorf("freeturn specs: %w", err)
	}
	if len(specs) == 0 {
		return errors.New("freeturn: no servers in specs")
	}

	newCancels := make([]context.CancelFunc, 0, len(specs))
	newDones := make([]chan struct{}, 0, len(specs))
	newStreams := make([]*atomic.Int32, 0, len(specs))
	for _, s := range specs {
		cfg, links, err := buildClientConfig(s.URI, s.Listen, s.VKLink, s.Streams)
		if err != nil {
			// Roll back any relays already started so we don't leak half a session.
			for _, c := range newCancels {
				c()
			}
			return fmt.Errorf("freeturn config (%s): %w", s.Listen, err)
		}
		ctx, cancelFn := context.WithCancel(context.Background())
		doneCh := make(chan struct{})
		st := &atomic.Int32{}
		newCancels = append(newCancels, cancelFn)
		newDones = append(newDones, doneCh)
		newStreams = append(newStreams, st)
		go func(rctx context.Context, c *config.Client, lks []string, d chan struct{}, counter *atomic.Int32) {
			defer close(d)
			// A panic inside a relay goroutine (provider/DTLS/TURN paths, VK API surprises) would
			// otherwise abort the WHOLE process and crash the Android app. Contain it here: log it,
			// zero this relay's stream counter (so ActiveRelays drops it), and let the other relays
			// keep serving — "even if one server dies, the connection still works".
			defer func() {
				if r := recover(); r != nil {
					counter.Store(0)
					log.Printf("[freeturn] relay panic recovered (listen=%s): %v", c.Proxy.Listen, r)
				}
			}()
			if rerr := run(rctx, c, lks, counter); rerr != nil && !errors.Is(rerr, context.Canceled) {
				log.Printf("[freeturn] relay stopped: %v", rerr)
			}
		}(ctx, cfg, links, doneCh, st)
	}
	cancels = newCancels
	dones = newDones
	relayStreams = newStreams
	running.Store(true)
	return nil
}

// buildClientConfig assembles a parsed client config + the VK call links for one relay, mirroring the
// CLI argument order (flags BEFORE the positional URI — Go's flag package stops at the first non-flag).
func buildClientConfig(uri, listenAddr, vkLink string, nStreams int) (*config.Client, []string, error) {
	// vkLink may carry several VK call links (newline/whitespace/comma separated). Each becomes an
	// independent VK call so the tunnel's streams span multiple calls and aggregate past VK's
	// per-call cap. The first link satisfies config validation; all are used for creds.
	links := splitLinks(vkLink)
	args := []string{"-listen", listenAddr}
	if len(links) > 0 {
		args = append(args, "-link", links[0])
	} else {
		// Allow empty vkLink when authorized in VK: vkauth auto-creates a call via calls.start.
		args = append(args, "-link", "auto")
		links = []string{""}
	}
	if nStreams > 0 {
		args = append(args, "-n", strconv.Itoa(nStreams))
	}
	if debug.Load() {
		args = append(args, "-debug")
	}
	args = append(args, uri)

	cfg, err := config.ParseClient(args, io.Discard)
	if err != nil {
		return nil, nil, fmt.Errorf("freeturn config: %w", err)
	}
	// App-owned values must win over values embedded in a share URI. This is especially important
	// for multi-server mode, where every relay gets a distinct loopback listener.
	cfg.Proxy.Listen = listenAddr
	if nStreams > 0 {
		cfg.TURN.N = nStreams
	}
	return cfg, links, nil
}

// Stop cancels all running relays and waits (bounded) for them to unwind.
func Stop() {
	defer func() { _ = recover() }()
	// Route any logging emitted by unwinding relay goroutines to Discard (pure Go) BEFORE we cancel:
	// once the app is tearing VK-TURN down, a late WriteLog into the now-detaching Android/JNI log
	// bridge could crash the process. The next Start re-registers the writer via SetLogWriter.
	log.SetOutput(io.Discard)
	mu.Lock()
	cs, ds := cancels, dones
	cancels, dones, relayStreams = nil, nil, nil
	mu.Unlock()
	for _, c := range cs {
		if c != nil {
			c()
		}
	}
	for _, d := range ds {
		if d == nil {
			continue
		}
		select {
		case <-d:
		case <-time.After(5 * time.Second):
		}
	}
	captchaActive.Store(false)
	running.Store(false)
}

// run mirrors cmd/client/main.go's runtime path with a cancelable context. links holds all VK
// call links (>=1); when more than one, credentials are fanned across them via multiProvider.
// connected is this relay's own live-stream counter (one per freeturn server) so ActiveRelays can
// report how many servers are up independently.
func run(ctx context.Context, cfg *config.Client, links []string, connected *atomic.Int32) error {
	logger := logx.New(cfg.Log.Debug)
	logger.Infof("freeturn client starting (listen=%s)", cfg.Proxy.Listen)
	dnsdial.SetLogger(logger)

	if cfg.DNS.Servers != nil {
		dnsdial.SetUDPDNSServers(cfg.DNS.Servers)
	}
	appDialer := dnsdial.AppDialer(cfg.DNS.Mode)
	dnsdial.InstallGlobalResolver(cfg.DNS.Mode)

	peer, err := net.ResolveUDPAddr("udp", cfg.Proxy.Peer)
	if err != nil {
		return fmt.Errorf("resolve peer addr: %w", err)
	}

	connectedStreams := connected
	prov, err := buildProvider(cfg, links, appDialer, connectedStreams, logger)
	if err != nil {
		return fmt.Errorf("provider init: %w", err)
	}
	logger.Infof("provider=%s links=%d", prov.Name(), len(links))

	// 1.2.0: Credentials.ServerAddr (single) became ServerAddrs ([]string, primary-first) and
	// GetCredsFunc now returns the candidate list so DialTURN can fall back across relay IPs.
	getCreds := func(ctx context.Context, streamID int) (string, string, []string, error) {
		c, cerr := prov.GetCredentials(ctx, streamID)
		if cerr != nil {
			return "", "", nil, cerr
		}
		return c.User, c.Pass, c.ServerAddrs, nil
	}

	// 4.0.0: the relays no longer take Host/Port/GetCreds — they get a Dial func that allocates one TURN
	// stream (session.link upstream). Same pacing between allocations as upstream.
	pacer := allocpace.New(allocpace.DefaultInterval)
	turn := cfg.TURN
	dial := func(ctx context.Context, streamID int) (*turndial.Stream, error) {
		if !pacer.Wait(ctx) {
			return nil, ctx.Err()
		}
		return udprelay.DialTURN(ctx, turn.Host, turn.Port, turn.TransportUDP, peer, streamID, getCreds, logger)
	}

	if cfg.Proxy.Mode != config.ProxyModeUDP {
		tcpDtlsDialer := &dtlsdial.Dialer{
			HandshakeTimeout: 30 * time.Second,
			HandshakeSem:     make(chan struct{}, dtlsHandshakeConcurrency),
		}
		// 3.2.0: tcpfwd/tcpfwdserver (round-robin or bond, chosen by useBond) were replaced upstream
		// by tcprelay/tcpserver - a session pool with allocpace-paced TURN allocation and round-robin
		// dispatch of new connections. Bond (byte-striping one TCP flow across every session) is gone;
		// the upstream author retired it in the same release, we are not reviving it. Auth wired here
		// (was missing in the old tcpfwd path) so auth-error backoff/credential-drop works in TCP mode
		// too, same as it already did for UDP below.
		tcpDeps := &tcprelay.Deps{
			DTLSDialer:       tcpDtlsDialer,
			Auth:             prov,
			Log:              logger,
			ConnectedStreams: connectedStreams,
		}
		tcpParams := &tcprelay.Params{
			Dial:       dial,
			Profile:    string(cfg.Obf.Profile),
			ObfKey:     cfg.Obf.Key,
			ObfTiming:  cfg.Obf.Timing,
			KCPProfile: cfg.KCP.Profile,
			ClientID:   cfg.ClientID,
		}
		return tcprelay.Run(ctx, tcpDeps, tcpParams, peer, cfg.Proxy.Listen, cfg.TURN.N)
	}

	udpDtlsDialer := &dtlsdial.Dialer{
		HandshakeTimeout: 20 * time.Second,
		HandshakeSem:     make(chan struct{}, dtlsHandshakeConcurrency),
	}
	udpParams := &udprelay.Params{
		Dial: dial,
		// 1.3.0 obf Codec profile (none | rtpopus | rtpopus2); threaded with the key.
		Profile:   string(cfg.Obf.Profile),
		ObfKey:    cfg.Obf.Key,
		ObfTiming: cfg.Obf.Timing,
		ClientID:  cfg.ClientID,
	}
	// 2.1.0: Run no longer binds cfg.Proxy.Listen itself — the caller owns the local-peer conn (so a
	// host can hand it an in-process pipe instead of a loopback socket) and Run closes it on ctx done.
	// It also takes an OnTURNServer callback for the new route manager; that manager pokes OS routing
	// tables, which we neither need nor are allowed to do from inside the VPN process — pass nil.
	listenConn, err := (&net.ListenConfig{}).ListenPacket(ctx, "udp", cfg.Proxy.Listen)
	if err != nil {
		return fmt.Errorf("udprelay listen %s: %w", cfg.Proxy.Listen, err)
	}
	// Free the port the moment the session is cancelled. Run only closes it once it returns, which
	// can be minutes after Stop (in-flight DTLS/TURN handshakes), past Stop's bounded wait — and the
	// next Start then failed "bind: address already in use" while the app reported "connected".
	// Same as tcprelay does with its listener.
	stopCloser := context.AfterFunc(ctx, func() { _ = listenConn.Close() })
	defer stopCloser()
	return udprelay.Run(ctx, udpDtlsDialer, prov, logger, connectedStreams, nil, udpParams, peer, listenConn, cfg.TURN.N)
}

// buildProvider mirrors cmd/client/main.go, but builds one VK provider per link and fans streams
// across them (multiProvider) when more than one call link is supplied.
func buildProvider(cfg *config.Client, links []string, dialer net.Dialer, connected *atomic.Int32, logger logx.Logger) (provider.Provider, error) {
	switch cfg.Provider.Name {
	case config.ProviderVK:
		if len(links) == 0 {
			links = cfg.VK.Links
		}
		vkSessionMu.Lock()
		cookies, ua := vkCookies, vkUserAgent
		vkSessionMu.Unlock()
		acc := vk.NewAccount(vk.AccountConfig{
			Dialer:          dialer,
			Platform:        string(cfg.VK.Platform),
			FingerprintSeed: cfg.ClientID,
			Initial: vk.SessionData{
				Cookies:   cookies,
				UserAgent: ua,
			},
			Log: logger,
		})
		provs := make([]provider.Provider, 0, len(links))
		for _, link := range links {
			p, err := vk.New(vk.Config{
				// vkauth prepends "https://vk.com/call/join/", so Link must be the BARE join code;
				// normalize the same way config.ParseClient does (else the URL gets doubled →
				// VK error 9008 "Join link is not valid").
				Link:            normalizeVKLink(link),
				Account:         acc,
				StreamsPerCache: cfg.VK.StreamsPerCred,
				Log:             logger,
			})
			if err != nil {
				return nil, err
			}
			provs = append(provs, p)
		}
		if len(provs) == 1 {
			return provs[0], nil
		}
		return &multiProvider{providers: provs}, nil
	case config.ProviderWorkspace:
		if len(links) == 0 {
			links = cfg.VK.Links
		}
		provs := make([]provider.Provider, 0, len(links))
		for _, link := range links {
			p, err := workspace.New(link, dialer, false)
			if err != nil {
				return nil, err
			}
			provs = append(provs, p)
		}
		if len(provs) == 1 {
			return provs[0], nil
		}
		return &multiProvider{providers: provs}, nil
	default:
		return nil, fmt.Errorf("unknown provider %q", cfg.Provider.Name)
	}
}

// normalizeVKLink extracts the bare VK call join code from a full link (mirrors config.ParseClient):
// "https://vk.com/call/join/CODE" → "CODE". Idempotent for an already-bare code.
func normalizeVKLink(s string) string {
	s = strings.TrimSpace(s)
	if strings.EqualFold(s, "auto") {
		return ""
	}
	parts := strings.Split(s, "join/")
	link := parts[len(parts)-1]
	if idx := strings.IndexAny(link, "/?#"); idx != -1 {
		link = link[:idx]
	}
	return link
}

// splitLinks parses one or more VK call links from a single string (newline, comma, or whitespace
// separated), trimming blanks.
func splitLinks(s string) []string {
	fields := strings.FieldsFunc(s, func(r rune) bool {
		return r == '\n' || r == '\r' || r == '\t' || r == ' ' || r == ','
	})
	out := make([]string, 0, len(fields))
	for _, f := range fields {
		if f = strings.TrimSpace(f); f != "" {
			out = append(out, f)
		}
	}
	return out
}
