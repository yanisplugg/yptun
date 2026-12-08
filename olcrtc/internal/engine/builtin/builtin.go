// Package builtin wires the built-in auth providers to their engines and
// registers a name-keyed factory that transports use to obtain an
// [engine.Session]. When the auth provider is "none" the caller supplies
// engine/URL/token directly; otherwise the named provider issues credentials
// and the engine it reports is constructed.
package builtin

import (
	"context"
	"errors"
	"fmt"
	"net/netip"
	"slices"
	"sync"

	"github.com/openlibrecommunity/olcrtc/internal/auth"
	authDion "github.com/openlibrecommunity/olcrtc/internal/auth/dion"
	authJitsi "github.com/openlibrecommunity/olcrtc/internal/auth/jitsi"
	authKtalk "github.com/openlibrecommunity/olcrtc/internal/auth/ktalk"
	authMaxCalls "github.com/openlibrecommunity/olcrtc/internal/auth/maxcalls"
	authMtsLink "github.com/openlibrecommunity/olcrtc/internal/auth/mtslink"
	authSaluteJazz "github.com/openlibrecommunity/olcrtc/internal/auth/salutejazz"
	authTelemost "github.com/openlibrecommunity/olcrtc/internal/auth/telemost"
	authVKCalls "github.com/openlibrecommunity/olcrtc/internal/auth/vkcalls"
	authWBStream "github.com/openlibrecommunity/olcrtc/internal/auth/wbstream"
	"github.com/openlibrecommunity/olcrtc/internal/engine"
	engineDion "github.com/openlibrecommunity/olcrtc/internal/engine/dion"
	"github.com/openlibrecommunity/olcrtc/internal/engine/goolom"
	engineJitsi "github.com/openlibrecommunity/olcrtc/internal/engine/jitsi"
	engineMaxCalls "github.com/openlibrecommunity/olcrtc/internal/engine/maxcalls"
	engineMtsLink "github.com/openlibrecommunity/olcrtc/internal/engine/mtslink"
	engineSaluteJazz "github.com/openlibrecommunity/olcrtc/internal/engine/salutejazz"
	engineVKCalls "github.com/openlibrecommunity/olcrtc/internal/engine/vkcalls"
	"github.com/openlibrecommunity/olcrtc/internal/protect"
)

// defaultDirectEngine is used by the "none" provider when the config does not
// name an engine explicitly.
const defaultDirectEngine = "livekit"

// ErrProviderNotFound is returned when an unregistered provider name is requested.
var ErrProviderNotFound = errors.New("auth provider not found")

// ErrAuthFailed wraps an auth provider rejection. It pairs with the inner
// provider error returned from [Open].
var ErrAuthFailed = errors.New("auth provider rejected the request")

// Config holds the inputs to [Open]. The fields mirror the subset of
// transport.Config that engines consume.
type Config struct {
	RoomURL             string
	Name                string
	OnData              func([]byte)
	OnPeerData          func(peerID string, data []byte)
	OnDatagram          func([]byte)
	OnPeerDatagram      func(peerID string, data []byte)
	DNSServer           string
	Resolver            protect.Lookup
	DTLSProfile         engine.DTLSProfile
	ICELocalIP          netip.Addr // ai-generated: the field (net.ice_local_ip)
	ProxyAddr           string
	ProxyPort           int
	RequireTargetedPeer bool
	// ServerSide is true when the transport serves many peers.
	ServerSide bool
	// Engine, URL, Token are honoured only for the "none" provider (direct
	// engine access); other providers derive them from their auth flow.
	Engine string
	URL    string
	Token  string
	// ProviderToken is an optional pre-issued account token forwarded to the auth
	// provider so it can act as that account instead of running its guest
	// flow (e.g. a WB Stream account token). Empty uses the guest flow.
	ProviderToken string
	// DefaultICE is the ICE mode for a room link without a hint of its own,
	// handed to the auth provider (auth.Config.DefaultICE). ai-generated.
	DefaultICE string
}

// Factory creates an engine session for a given provider.
type Factory func(ctx context.Context, cfg Config) (engine.Session, error)

//nolint:gochecknoglobals // process-wide provider registry
var (
	registryMu sync.RWMutex
	registry   = map[string]Factory{}
)

// Register adds a provider factory.
func Register(name string, f Factory) {
	registryMu.Lock()
	defer registryMu.Unlock()

	registry[name] = f
}

// Open looks up the provider factory and creates an engine session.
func Open(ctx context.Context, name string, cfg Config) (engine.Session, error) {
	registryMu.RLock()
	factory, ok := registry[name]
	registryMu.RUnlock()

	if !ok {
		return nil, fmt.Errorf("%w: %q", ErrProviderNotFound, name)
	}

	return factory(ctx, cfg)
}

// Available reports all registered provider names, sorted.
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

// RegisterDefaults wires the built-in providers: jitsi, telemost, wbstream,
// salutejazz, vkcalls, mtslink, dion, ktalk, max and "none" (direct engine access).
func RegisterDefaults() {
	registerLivekitEngine()
	engine.Register("goolom", goolom.New)
	engine.Register("jitsi", engineJitsi.New)
	engine.Register("salutejazz", engineSaluteJazz.New)
	engine.Register("vkcalls", engineVKCalls.New)
	engine.Register("mtslink", engineMtsLink.New)
	engine.Register("dion", engineDion.New)
	engine.Register("max", engineMaxCalls.New)
	register("wbstream", authWBStream.Provider{})
	register("telemost", authTelemost.Provider{})
	register("jitsi", authJitsi.Provider{})
	register("salutejazz", authSaluteJazz.New())
	register("vkcalls", authVKCalls.New())
	register("mtslink", authMtsLink.New())
	register("dion", authDion.New())
	register("ktalk", authKtalk.New())
	register("max", authMaxCalls.Provider{})
	register("none", nil)
}

// register adds a provider factory. A nil provider means direct engine access:
// the caller supplies engine/URL/token through [Config] and no auth flow runs.
func register(name string, provider auth.Provider) {
	if provider != nil {
		auth.Register(name, provider)
	}
	Register(name, func(ctx context.Context, cfg Config) (engine.Session, error) {
		engineName, creds, refresh, err := resolveCredentials(ctx, provider, cfg)
		if err != nil {
			return nil, err
		}

		sess, err := engine.New(ctx, engineName, engineConfig(cfg, creds, refresh))
		if err != nil {
			return nil, fmt.Errorf("engine new: %w", err)
		}

		return sess, nil
	})
}

// engineConfig is the engine's config for a session of cfg with creds.
//
// ai-generated: split out of register so a test can see what an engine gets
// (net.ice_local_ip).
func engineConfig(
	cfg Config, creds engine.Credentials, refresh func(context.Context) (engine.Credentials, error),
) engine.Config {
	return engine.Config{
		URL:                 creds.URL,
		Token:               creds.Token,
		Extra:               creds.Extra,
		Name:                cfg.Name,
		OnData:              cfg.OnData,
		OnPeerData:          cfg.OnPeerData,
		OnDatagram:          cfg.OnDatagram,
		OnPeerDatagram:      cfg.OnPeerDatagram,
		DNSServer:           cfg.DNSServer,
		Resolver:            cfg.Resolver,
		DTLSProfile:         cfg.DTLSProfile,
		ICELocalIP:          cfg.ICELocalIP,
		ProxyAddr:           cfg.ProxyAddr,
		ProxyPort:           cfg.ProxyPort,
		RequireTargetedPeer: cfg.RequireTargetedPeer,
		ServerSide:          cfg.ServerSide,
		Refresh:             refresh,
	}
}

// resolveCredentials returns the engine to build, the credentials to build it
// with and, for auth-backed providers, a callback that re-issues them when the
// engine needs to reconnect with fresh ones.
func resolveCredentials(
	ctx context.Context,
	provider auth.Provider,
	cfg Config,
) (string, engine.Credentials, func(context.Context) (engine.Credentials, error), error) {
	if provider == nil {
		engineName := cfg.Engine
		if engineName == "" {
			engineName = defaultDirectEngine
		}

		return engineName, engine.Credentials{URL: cfg.URL, Token: cfg.Token}, nil, nil
	}

	authCfg := auth.Config{
		RoomURL:    cfg.RoomURL,
		Name:       cfg.Name,
		Token:      cfg.ProviderToken,
		DNSServer:  cfg.DNSServer,
		Resolver:   cfg.Resolver,
		ProxyAddr:  cfg.ProxyAddr,
		ProxyPort:  cfg.ProxyPort,
		DefaultICE: cfg.DefaultICE,
	}

	issue := func(ctx context.Context) (engine.Credentials, error) {
		creds, err := provider.Issue(ctx, authCfg)
		if err != nil {
			return engine.Credentials{}, fmt.Errorf("%w: %w", ErrAuthFailed, err)
		}

		return engine.Credentials{URL: creds.URL, Token: creds.Token, Extra: creds.Extra}, nil
	}

	creds, err := issue(ctx)
	if err != nil {
		return "", engine.Credentials{}, nil, err
	}

	return provider.Engine(), creds, issue, nil
}
