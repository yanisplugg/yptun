// Package jitsi implements an engine.Session backed by Jitsi Meet's
// XMPP, Jingle, colibri-ws, SCTP, and WebRTC protocols.
//
// A session joins the MUC, waits for Jicofo's session-initiate after another
// participant arrives, opens the JVB bridge for bytes, and negotiates a pion
// PeerConnection when SCTP or video requires one. The auth provider parses the
// room URL and passes the host in engine.Config.URL and room in Extra["room"].
package jitsi

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/pion/webrtc/v4"
	"github.com/zarazaex69/j"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
	"github.com/openlibrecommunity/olcrtc/internal/logger"
	"github.com/openlibrecommunity/olcrtc/internal/protect"
	"github.com/openlibrecommunity/olcrtc/internal/relaywin"
)

const (
	defaultNick       = "olcrtc"
	credentialKeyRoom = "room"
	// credentialKeySignal carries a signalling URL (see Session.signalURL).
	credentialKeySignal = "signal"
	// credentialKeyFrame names the bridge frame format of the credentials:
	// absent is plain jitsi's OLR1, frameSequenced is Talk's OLR2.
	credentialKeyFrame = "frame"
	// frameSequenced is the frame mode of a Kontur Talk session.
	frameSequenced = "seq1"
	maxReconnects  = 5
	// defaultSendQueueSize bounds what waits for the bridge, per destination.
	// At the ~5 Mbit/s a JVB relay carries, 32 frames of 16 KB is under a
	// second of queue. Control pings and pongs share this path with bulk
	// data, and a pong that waits longer than the liveness timeout is a
	// session torn down. 5000 was minutes of queue, and a full queue was an
	// error that closed smux at once (olcbox #15).
	defaultSendQueueSize = 32
	// peerQueueIdle is how long an untouched per-peer queue lives. Peer IDs
	// are data epochs, so a client that reconnects arrives under a new one;
	// on a server that runs for days the map would otherwise only grow.
	peerQueueIdle = time.Minute
)

var (
	// ErrSessionClosed is returned when an operation is attempted on a closed session.
	ErrSessionClosed = errors.New("jitsi session closed")
	// ErrBridgeNotReady is returned when send is attempted before the bridge is open.
	ErrBridgeNotReady = errors.New("jitsi bridge not ready")
	// ErrSendTooLarge is returned when a payload exceeds the JVB message limit.
	ErrSendTooLarge = errors.New("jitsi payload exceeds bridge max-message-size")
	// ErrHostRequired is returned when no Jitsi host was supplied.
	ErrHostRequired = errors.New("jitsi host required")
	// ErrRoomRequired is returned when no Jitsi room was supplied.
	ErrRoomRequired = errors.New("jitsi room required")
	// ErrSignalURL is returned when the signalling URL of the credentials is
	// not a plain wss:// URL the synthesised config.js can carry in quotes.
	ErrSignalURL = errors.New("jitsi signalling URL refused")
	// ErrUnknownFrameMode is returned when the credentials name a frame mode
	// this engine does not speak.
	ErrUnknownFrameMode = errors.New("jitsi frame mode refused")
	// errNoPeer reports that a full reconnect joined the room without a peer.
	errNoPeer = errors.New("no peer in room")
)

// Session is the Jitsi engine handle.
type Session struct {
	engine.Reconnector
	engine.VideoTrackState

	// credMu guards host, room and signalURL, which a refresh replaces; read
	// them through target.
	credMu     sync.RWMutex
	host       string
	room       string
	name       string
	resolver   protect.Lookup
	pion       engine.PionSession // ai-generated: replaces dtlsProfile (net.ice_local_ip)
	httpClient *http.Client
	// configJSLimits times config.js discovery; its zero fields take the
	// constants. Tests shorten them.
	//
	// ai-generated: added with the config.js guard (ghostlane#22).
	configJSLimits configJSLimits
	// signalURL is the signalling WebSocket URL of credentials that carry
	// one (Kontur Talk); non-empty marks a signal session, and the config.js
	// guard answers with it.
	signalURL string
	// turns is the signal session's TURN rotation (turnhosts.go); it lives
	// here, not on a peer connection, so a rejoin keeps what it learned.
	turns turnRotation
	// relayDeadline is how long a relay pair may take to bring SCTP up; zero
	// takes relaySCTPDeadline. Tests shorten it.
	relayDeadline time.Duration
	// cur is the session's current attempt (turnhosts.go); a bridge wait that
	// ends for another one asks for nothing.
	cur atomic.Pointer[attempt]
	// waitSCTP stands in for the library's bridge wait in tests; nil means
	// the real one.
	waitSCTP func(ctx context.Context, jSess *j.Session) error
	// sctpPending is set while a bridge SCTP is being opened on the current
	// peer connection.
	sctpPending atomic.Bool
	// sequenced is the session's frame mode, fixed by New from the first
	// credentials: a refresh replaces host, room and signalling URL, never
	// this. seqOut holds the numbering lane toward each destination, seqIn
	// the stream of each sending endpoint (seqframe.go), both under seqMu.
	sequenced bool
	seqMu     sync.Mutex
	seqOut    map[string]*seqLane
	seqIn     map[string]*seqStream
	seqTick   uint64
	// seqNow stands in for the clock of the reset repeat in tests.
	seqNow func() time.Time
	// refresh issues fresh credentials before every rejoin; nil keeps the
	// session's own.
	refresh func(context.Context) (engine.Credentials, error)

	onData              func([]byte)
	onPeerData          func(peerID string, data []byte)
	requireTargetedPeer bool
	jSess               atomic.Pointer[j.Session]
	jSessMu             sync.Mutex
	jSessReady          chan struct{}

	pcMu          sync.Mutex
	pc            *webrtc.PeerConnection
	pcCtx         context.Context //nolint:containedctx // tied to PC lifetime
	pcCancel      context.CancelFunc
	trickleCancel context.CancelFunc

	sendQueue chan []byte
	// backlogGauge stands in for bridgeBacklog in tests; nil means the real
	// gauge. See waitBridgeRoom.
	backlogGauge func() int
	// sendHook stands in for the bridge in tests: every frame the session
	// puts on the bridge goes to it instead. nil means the live bridge.
	//
	// ai-generated: the seam the relay window's tests drive sessions
	// through (olcrtc#15).
	sendHook func(to string, frame []byte) error
	// relayWins holds the end-to-end window toward each destination, sized
	// per leg (internal/relaywin), see relaywindow.go. relayTiming is the
	// timing it was made with; a test shortens the window's timers by
	// replacing both.
	//
	// ai-generated: the relay window's state (olcrtc#15).
	relayWins   *relaywin.Windows
	relayTiming relaywin.Timing
	// askVideo stands in for the session's RequestVideo in tests; nil means
	// the real one. See requestPeerVideo.
	//
	// ai-generated: this field.
	askVideo func(ctx context.Context, jSess *j.Session) error
	// peerQueues holds one bounded queue per addressed peer, so a client that
	// cannot drain its share does not hold the room's other clients behind
	// it. peerWake is buffered(1): "some peer queue has data".
	peerQueueMu  sync.Mutex
	peerQueues   map[string]*peerQueue
	peerWake     chan struct{}
	bridgeReady  atomic.Bool
	bridgeGen    atomic.Uint64
	closed       atomic.Bool
	reconnecting atomic.Bool

	goMu sync.Mutex
	// recvMu admits one recvLoop at a time; see recvLoop.
	recvMu   sync.Mutex
	goClosed bool

	lastReconnectAt atomic.Int64
	localEpoch      atomic.Uint32
	peerEpoch       atomic.Uint32
	peerEndpoint    atomic.Pointer[string]
	// peerEndpointListed is the latch (the pointer held in peerEndpoint) that
	// the occupant list has named; see serverMissing.
	peerEndpointListed atomic.Pointer[string]
	// occupants stands in for the live session's endpoint list in tests;
	// presenceEvery is the presence poll's period (zero: presencePoll).
	occupants     func() []string
	presenceEvery time.Duration
	// peerEndpointSeen is when a frame last arrived from the latched
	// endpoint, in unix nanoseconds; see broadcastTarget.
	peerEndpointSeen atomic.Int64
	peerEpochMu      sync.Mutex
	peerEpochs       map[string]uint32
	peerVideoSSRC    atomic.Uint32
	// sourceOwners is which endpoint owns which source, as the session's
	// stanzas announce them: the bridge's own, which the peerVideoSSRC
	// latch skips, and the peers', which tell the latch when the source
	// holding it is gone.
	//
	// ai-generated: this field.
	sourceOwners atomic.Pointer[map[uint32]string]

	done     chan struct{}
	doneOnce sync.Once
	cancel   context.CancelFunc
	runCtx   context.Context //nolint:containedctx // engine owns supervisor lifetime
	wg       sync.WaitGroup
}

// peerQueue is one peer's share of the bridge, with the bookkeeping that
// lets it be dropped safely: refs counts senders that hold the channel and
// may still push into it, lastUsed is when it last took a frame.
type peerQueue struct {
	ch       chan []byte
	refs     int
	lastUsed time.Time
}

// New creates a Jitsi engine session.
func New(_ context.Context, cfg engine.Config) (engine.Session, error) {
	host := normaliseHost(cfg.URL)
	if host == "" {
		return nil, ErrHostRequired
	}
	var room string
	if cfg.Extra != nil {
		room = strings.TrimSpace(cfg.Extra[credentialKeyRoom])
	}
	if room == "" {
		return nil, ErrRoomRequired
	}
	var signalURL string
	if cfg.Extra != nil {
		signalURL = strings.TrimSpace(cfg.Extra[credentialKeySignal])
	}
	if err := checkSignalURL(signalURL); err != nil {
		return nil, err
	}
	var frameMode string
	if cfg.Extra != nil {
		frameMode = strings.TrimSpace(cfg.Extra[credentialKeyFrame])
	}
	if frameMode != "" && frameMode != frameSequenced {
		return nil, ErrUnknownFrameMode
	}
	name := sanitiseNick(cfg.Name)
	if name == "" {
		name = defaultNick
	}

	timing := sessionRelayTiming()
	runCtx, cancel := context.WithCancel(context.Background())
	s := &Session{
		host:                host,
		room:                room,
		signalURL:           signalURL,
		sequenced:           frameMode == frameSequenced,
		seqOut:              make(map[string]*seqLane),
		seqIn:               make(map[string]*seqStream),
		refresh:             cfg.Refresh,
		name:                name,
		resolver:            cfg.Resolver,
		pion:                cfg.Pion(), // ai-generated (net.ice_local_ip)
		httpClient:          protect.NewHTTPClient(cfg.Resolver),
		onData:              cfg.OnData,
		onPeerData:          cfg.OnPeerData,
		requireTargetedPeer: cfg.RequireTargetedPeer,
		sendQueue:           make(chan []byte, defaultSendQueueSize),
		peerQueues:          make(map[string]*peerQueue),
		relayTiming:         timing,
		relayWins:           relaywin.New(timing),
		peerWake:            make(chan struct{}, 1),
		peerEpochs:          make(map[string]uint32),
		jSessReady:          make(chan struct{}),
		done:                make(chan struct{}),
		cancel:              cancel,
		runCtx:              runCtx,
	}
	s.Configure(engine.ReconnectorConfig{
		MaxAttempts:   maxReconnects,
		CountFailures: true,
		Reconnect: func(ctx context.Context) error {
			err := s.reconnect(ctx)
			if errors.Is(err, errNoPeer) {
				logger.Infof("jitsi: waiting for peer in room (not a failure)")
			}
			return err
		},
		IsNonFailure: func(err error) bool {
			return errors.Is(err, errNoPeer)
		},
		OnError: func(err error) {
			logger.Warnf("jitsi reconnect failed: %v", err)
		},
		OnLimit:     s.signalEnded,
		LimitReason: "jitsi reconnect limit reached",
	})
	s.localEpoch.Store(randomEpoch())
	return s, nil
}

// goLaunch starts a tracked goroutine unless Close has started waiting.
func (s *Session) goLaunch(fn func()) {
	s.goMu.Lock()
	if s.goClosed {
		s.goMu.Unlock()
		return
	}
	s.wg.Add(1)
	s.goMu.Unlock()

	go func() {
		defer s.wg.Done()
		fn()
	}()
}

func (s *Session) stopLaunching() {
	s.goMu.Lock()
	s.goClosed = true
	s.goMu.Unlock()
}

// Connect joins the MUC and waits for Jicofo asynchronously because Jicofo
// only sends session-initiate after another participant joins.
func (s *Session) Connect(ctx context.Context) error {
	if s.closed.Load() {
		return ErrSessionClosed
	}

	logger.Infof("jitsi: joining MUC %s as %s …", s.where(), s.name)
	// ai-generated: joinMUC puts config.js discovery under the library and
	// falls back to the docker-jitsi-meet domain (ghostlane#22).
	jSess, err := s.joinMUC(ctx)
	if err != nil {
		return err
	}
	s.setJSession(jSess)
	logger.Infof("jitsi: MUC joined %s; waiting for peer …", s.where())

	s.goLaunch(s.sendLoop)
	s.goLaunch(s.recvLoop)
	s.goLaunch(s.waitForJingle)
	s.goLaunch(s.bridgeKeepalive)
	s.goLaunch(s.xmppKeepalive)
	s.goLaunch(s.watchPeerPresence)
	return nil
}

// Close terminates media before leaving the MUC, matching Jitsi's graceful
// leave order and preventing new tracked goroutines before Wait starts.
func (s *Session) Close() error {
	if !s.closed.CompareAndSwap(false, true) {
		return nil
	}

	jSess := s.jSess.Load()
	s.pcMu.Lock()
	pc := s.pc
	s.pc = nil
	pcCancel := s.pcCancel
	s.pcCancel = nil
	s.pcCtx = nil
	s.pcMu.Unlock()
	if pcCancel != nil {
		pcCancel()
	}
	if pc != nil {
		_ = pc.Close()
	}
	if jSess != nil {
		s.closeJSession(jSess)
	}
	s.setJSession(nil)
	s.bridgeReady.Store(false)

	if s.cancel != nil {
		s.cancel()
	}
	s.doneOnce.Do(func() { close(s.done) })
	s.stopLaunching()

	stopped := make(chan struct{})
	go func() {
		s.wg.Wait()
		close(stopped)
	}()
	select {
	case <-stopped:
	case <-time.After(2 * time.Second):
	}
	return nil
}

// ResetPeer clears endpoint and epoch binding after an upper-layer handshake failure.
func (s *Session) ResetPeer() {
	s.peerEndpoint.Store(nil)
	s.peerEpoch.Store(0)
	s.resetPeerEpochs()
}

func (s *Session) notifyReconnect() {
	s.NotifyReconnect()
}

func (s *Session) reconnectAllowed() bool {
	return s.ShouldReconnect()
}

// WatchConnection services reconnect requests until the session ends.
func (s *Session) WatchConnection(ctx context.Context) {
	s.Watch(ctx, s.done)
}

// Reconnect requests a bridge rebuild from the shared supervisor.
func (s *Session) Reconnect(reason string) {
	s.requestReconnect(reason)
}

// CanSend reports whether the configured byte or video path is ready.
func (s *Session) CanSend() bool {
	if s.closed.Load() {
		return false
	}
	if s.onData == nil && s.onPeerData == nil {
		s.pcMu.Lock()
		ready := s.pc != nil && s.pc.ConnectionState() == webrtc.PeerConnectionStateConnected
		s.pcMu.Unlock()
		return ready
	}
	return s.bridgeReady.Load()
}

// SubscriberCanSend reports whether the subscriber path is ready to send.
func (s *Session) SubscriberCanSend() bool {
	return s.CanSend()
}

// GetBufferedAmount estimates bytes pending in the bridge's message queue.
func (s *Session) GetBufferedAmount() uint64 {
	jSess := s.jSess.Load()
	if jSess == nil {
		return 0
	}
	depth := jSess.BridgeSendQueueDepth()
	if depth <= 0 {
		return 0
	}
	return uint64(depth) * uint64(bridgeMaxMessageSize)
}

// AddVideoTrack publishes a track immediately when a PC is live, or stores it
// for the next negotiation otherwise.
func (s *Session) AddVideoTrack(track webrtc.TrackLocal) error {
	s.StoreVideoTrack(track)

	s.pcMu.Lock()
	pc := s.pc
	s.pcMu.Unlock()
	if pc == nil {
		return nil
	}
	sender, err := pc.AddTrack(track)
	if err != nil {
		return fmt.Errorf("add track: %w", err)
	}
	s.drainSenderRTCP(sender)
	return nil
}

func (s *Session) signalEnded(reason string) {
	s.bridgeReady.Store(false)
	s.SignalEnded(reason)
}

// checkSignalURL accepts "" (a plain session) or a wss:// URL with a host
// that holds nothing the library's config.js reading could mistake for the
// end of the string: the library cuts a line's value at the first ';' or ',',
// reads quoted literals and drops a // comment outside them, and reads line
// by line. Quotes, backslash, angle brackets, blanks and control bytes are
// refused as well, so the URL can never leave the quotes it is written in.
// The error never carries the value.
func checkSignalURL(signal string) error {
	if signal == "" {
		return nil
	}
	if strings.ContainsFunc(signal, func(r rune) bool {
		return r < 0x20 || r == 0x7f || strings.ContainsRune("'\"\\<>;, ", r)
	}) {
		return fmt.Errorf("%w: it holds a character a config.js cannot carry", ErrSignalURL)
	}
	u, err := url.Parse(signal)
	if err != nil || u.Scheme != "wss" || u.Host == "" {
		return fmt.Errorf("%w: it is not a wss URL with a host", ErrSignalURL)
	}
	return nil
}
