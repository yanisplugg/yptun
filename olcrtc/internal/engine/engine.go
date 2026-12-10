// Package engine defines the wire-level transport engine that connects to a
// remote SFU. An engine is independent of how the room credentials were
// obtained: it accepts a signaling URL and an access token, and exposes the
// byte/video primitives the rest of olcrtc consumes.
//
// Engines model the SFU protocol family (e.g. LiveKit, Goolom). Service-
// specific bits (e.g. WB / Telemost API flows) live in the auth
// package, not here.
package engine

import (
	"context"
	"errors"
	"net/netip"
	"slices"
	"sync"

	"github.com/pion/webrtc/v4"

	"github.com/openlibrecommunity/olcrtc/internal/protect"
)

var (
	// ErrEngineNotFound is returned when a requested engine is not registered.
	ErrEngineNotFound = errors.New("engine not found")
	// ErrInvalidPeerID is returned when an authenticated routing peer ID is malformed.
	ErrInvalidPeerID = errors.New("invalid peer id")
)

// Credentials are produced by an auth provider - duplicated here to avoid an
// import cycle between engine and auth.
type Credentials struct {
	URL   string
	Token string
	Extra map[string]string
}

// Config is the runtime input to an engine factory. URL/Token are produced by
// an auth provider (or supplied directly by the caller for "none" auth).
// Extra carries engine-specific fields that don't fit the common shape
// (e.g. providers that need metadata beyond URL/token can pass it here).
//
// Refresh, when set, is called by an engine whose protocol requires fresh
// credentials on each reconnect (e.g. Goolom: every reconnect needs a new
// peerID/credentials tuple from the room-info HTTP endpoint). Engines that
// don't need this should ignore it.
type Config struct {
	URL        string
	Token      string
	Name       string
	Extra      map[string]string
	OnData     func([]byte)
	OnPeerData func(peerID string, data []byte)
	// OnDatagram receives unordered, lossy datagram payloads. Unlike OnData
	// they never pass through smux and the room may drop them.
	OnDatagram     func([]byte)
	OnPeerDatagram func(peerID string, data []byte)
	DNSServer      string
	Resolver       protect.Lookup
	// DTLSProfile selects a fixed ClientHello profile for this session;
	// empty keeps the stock Pion handshake. Validated before dialing.
	DTLSProfile DTLSProfile
	// ICELocalIP, when valid, is net.ice_local_ip, the address ICE gathers on:
	// host candidates and the bases of the UDP reflexive and relay ones; TCP and
	// TLS TURN are dialed by the routing table. What it bounds is the number of
	// TURN allocations.
	// Carriers pass it on through Pion().Options.
	// ai-generated: the field (net.ice_local_ip).
	ICELocalIP netip.Addr
	ProxyAddr  string
	ProxyPort  int
	// RequireTargetedPeer asks engines that multiplex room-wide messages to
	// ignore single-peer broadcast frames until the remote has addressed this
	// session's local epoch.
	RequireTargetedPeer bool
	// ServerSide is true when the transport above serves many peers (the
	// server end); false for the client end.
	ServerSide bool
	Refresh    func(ctx context.Context) (Credentials, error)
}

// Session is the engine-level runtime handle. It is shaped to match what
// the upper transport layer expects: send/receive bytes, optional video
// tracks, and lifecycle callbacks.
//
//nolint:interfacebloat // mirrors the historical provider.Provider surface that the rest of olcrtc consumes
type Session interface {
	Connect(ctx context.Context) error
	Send(data []byte) error
	Close() error
	SetReconnectCallback(cb func())
	SetShouldReconnect(fn func() bool)
	SetEndedCallback(cb func(string))
	WatchConnection(ctx context.Context)
	CanSend() bool
	// SubscriberCanSend reports whether the subscriber PC is connected.
	// Unlike CanSend, it does not require the publisher PC to be ready.
	SubscriberCanSend() bool
	GetBufferedAmount() uint64
	// Reconnect asks the engine to tear down and re-establish the underlying
	// SFU connection. Used by upper layers when a liveness probe declares the
	// provider dead before the engine has noticed (e.g. silent packet loss on
	// a video track). Implementations should be best-effort and idempotent;
	// reason is logged for diagnostics.
	Reconnect(reason string)
}

// PeerSession is implemented by engines that can address byte payloads to a
// specific remote endpoint and report the sender endpoint on receive.
type PeerSession interface {
	SendTo(peerID string, data []byte) error
}

// DatagramSession is implemented by engines that can send unordered, lossy
// datagrams independently of the reliable byte stream.
type DatagramSession interface {
	SendDatagram(data []byte) error
	DatagramCanSend() bool
}

// PeerDatagramSession is implemented by engines that can address lossy
// datagrams to a specific remote endpoint.
type PeerDatagramSession interface {
	SendDatagramTo(peerID string, data []byte) error
}

// PeerReadySession is implemented by engines that can signal when a remote
// peer has appeared in the shared room. WaitForPeer blocks until the first
// epoch frame from a remote participant is received, or ctx is cancelled.
type PeerReadySession interface {
	WaitForPeer(ctx context.Context) error
}

// PeerIdentity is implemented by engines that expose and confirm routing
// identities carried inside the encrypted tunnel handshake.
type PeerIdentity interface {
	LocalPeerID() string
	ConfirmPeer(peerID string) error
}

// PeerResetter is implemented by engines that retain a remote peer binding.
type PeerResetter interface {
	ResetPeer()
}

// PeerRetirer is implemented by engines that keep send state per remote peer
// under the server's peer sessions. RetirePeer is the server's word that its
// session on peerID has ended (transport.PeerLifecycle); the peer may come
// back under the same ID, so the engine ends what belonged to the old session
// and keeps what outlives it.
//
// ai-generated: this interface (olcrtc#49).
type PeerRetirer interface {
	RetirePeer(peerID string)
}

// PublishRateLimited is implemented by engines whose service polices how fast
// one participant may publish. A transport that publishes media asks its
// session for the ceiling and keeps what it writes under it; an engine that
// does not implement this, or that returns 0, is left unpaced and the relay
// itself decides what it takes.
//
// ai-generated: this interface (olcrtc#26).
type PublishRateLimited interface {
	// PublishRateLimit is the ceiling in bytes a second, or 0 for none.
	PublishRateLimit() int
}

// VideoCodecSelector is implemented by engines whose service forwards video
// in one codec and not the VP8 a video transport would publish on its own. A
// transport that dresses its bytes as video asks its session before it builds
// the track, and builds it in the codec named.
type VideoCodecSelector interface {
	// VideoCodec is the MIME type a published track has to carry, e.g.
	// webrtc.MimeTypeVP9.
	VideoCodec() string
}

// KeyframeRequestSource is implemented by engines whose relay asks a
// publisher for a keyframe (RTCP PLI or FIR) and forwards nothing of its
// track until one arrives. The handler is called for every request, from the
// engine's own goroutine; it must not block.
type KeyframeRequestSource interface {
	SetKeyframeRequestHandler(cb func())
}

// VideoTrackCapable is implemented by engines that can exchange video tracks.
type VideoTrackCapable interface {
	AddVideoTrack(track webrtc.TrackLocal) error
	SetVideoTrackHandler(cb func(*webrtc.TrackRemote, *webrtc.RTPReceiver))
}

// Factory creates a new engine session.
type Factory func(ctx context.Context, cfg Config) (Session, error)

//nolint:gochecknoglobals // process-wide engine registry
var (
	registryMu sync.RWMutex
	registry   = make(map[string]Factory)
)

// Register adds an engine factory to the registry.
func Register(name string, factory Factory) {
	registryMu.Lock()
	defer registryMu.Unlock()

	registry[name] = factory
}

// New creates an engine session by name.
func New(ctx context.Context, name string, cfg Config) (Session, error) {
	registryMu.RLock()
	factory, ok := registry[name]
	registryMu.RUnlock()
	if !ok {
		return nil, ErrEngineNotFound
	}
	return factory(ctx, cfg)
}

// Available returns the list of registered engine names.
func Available() []string {
	registryMu.RLock()
	defer registryMu.RUnlock()

	names := make([]string, 0, len(registry))
	for name := range registry {
		names = append(names, name)
	}
	slices.Sort(names)
	return names
}
