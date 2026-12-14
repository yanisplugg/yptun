// Package vk реализует provider.Provider для получения TURN-реквизитов VK Calls
// через авторизованную веб-сессию учётной записи VK.
package vk

import (
	"context"
	"fmt"
	"net"
	"strings"
	"time"

	"github.com/samosvalishe/free-turn-proxy/internal/logx"
	"github.com/samosvalishe/free-turn-proxy/internal/provider"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/browserprofile"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/vkauth"
	"github.com/samosvalishe/free-turn-proxy/internal/statedir"
)

type SessionData = vkauth.SessionData

var (
	ErrSessionRequired = vkauth.ErrSessionRequired
	ErrSessionExpired  = vkauth.ErrSessionExpired
	ErrAuthCancelled   = vkauth.ErrAuthCancelled
	ErrInvalidCookies  = vkauth.ErrInvalidCookies
)

func DefaultSessionPaths() []string { return statedir.Paths(vkauth.SessionFile) }

func ParseSessionInput(raw string) (SessionData, error) { return vkauth.ParseSessionInput(raw) }
func LoadSessionFile(path string) (SessionData, error)  { return vkauth.LoadSessionFile(path) }
func LoadSession(paths []string) (SessionData, bool)    { return vkauth.LoadSession(paths) }
func SaveSession(paths []string, s SessionData) bool    { return vkauth.SaveSession(paths, s) }
func ClearSession(paths []string) error                 { return vkauth.ClearSession(paths) }

type AccountConfig struct {
	Dialer               net.Dialer
	Platform             string
	FingerprintSeed      string
	StatePaths           []string
	KeepStateOnExpire    bool
	Initial              SessionData
	WaitForAuth          bool
	AuthWaitTimeout      time.Duration
	OnAuthRequired       func()
	OnCookiesUpdated     func(cookies string)
	OnSessionInvalidated func()
	Log                  logx.Logger
}

// Account разделяется между всеми ссылками VK внутри одной сессии.
type Account struct {
	inner *vkauth.Account
}

func NewAccount(cfg AccountConfig) *Account {
	return &Account{
		inner: vkauth.NewAccount(vkauth.AccountConfig{
			Dialer:               cfg.Dialer,
			Platform:             browserprofile.PlatformFromString(cfg.Platform),
			FingerprintSeed:      cfg.FingerprintSeed,
			StatePaths:           cfg.StatePaths,
			KeepStateOnExpire:    cfg.KeepStateOnExpire,
			Initial:              cfg.Initial,
			WaitForAuth:          cfg.WaitForAuth,
			AuthWaitTimeout:      cfg.AuthWaitTimeout,
			OnAuthRequired:       cfg.OnAuthRequired,
			OnCookiesUpdated:     cfg.OnCookiesUpdated,
			OnSessionInvalidated: cfg.OnSessionInvalidated,
			Log:                  cfg.Log,
		}),
	}
}

func (a *Account) SetSession(cookies, ua string) error { return a.inner.SetSession(cookies, ua) }
func (a *Account) CancelAuth()                         { a.inner.CancelAuth() }
func (a *Account) ClearSession() error                 { return a.inner.ClearSession() }
func (a *Account) HasSession() bool                    { return a.inner.HasSession() }
func (a *Account) Cookies() string                     { return a.inner.Cookies() }
func (a *Account) AuthPending() bool                   { return a.inner.AuthPending() }
func (a *Account) SetDialer(d net.Dialer)              { a.inner.SetDialer(d) }
func (a *Account) Close()                              { a.inner.Close() }

type Config struct {
	Link            string
	Account         *Account
	StreamsPerCache int
	Log             logx.Logger
}

type Provider struct {
	link    string
	account *vkauth.Account
	store   *vkauth.Store
	log     logx.Logger
}

func New(cfg Config) (*Provider, error) {
	if cfg.Account == nil || cfg.Account.inner == nil {
		return nil, fmt.Errorf("vk: nil Account")
	}
	log := cfg.Log
	if log == nil {
		log = logx.Nop()
	}
	link := strings.TrimSpace(cfg.Link)
	if strings.EqualFold(link, "auto") {
		link = ""
	}
	return &Provider{
		link:    link,
		account: cfg.Account.inner,
		store:   vkauth.NewStore(cfg.StreamsPerCache),
		log:     log,
	}, nil
}

func (p *Provider) GetCredentials(ctx context.Context, streamID int) (provider.Credentials, error) {
	cache := p.store.Get(streamID)
	cacheID := p.store.CacheID(streamID)

	if creds, addrs, ok := cache.Lookup(p.link, streamID); ok {
		p.log.Debugf("[STREAM %d] [VK Auth] Using cached credentials (cache=%d, expires in %v, server=%s)",
			streamID, cacheID, time.Until(creds.ExpiresAt).Round(time.Second), addrs[0])
		return provider.Credentials{User: creds.Username, Pass: creds.Password, ServerAddrs: addrs}, nil
	}

	cache.FetchMu.Lock()
	defer cache.FetchMu.Unlock()

	if creds, addrs, ok := cache.Lookup(p.link, streamID); ok {
		return provider.Credentials{User: creds.Username, Pass: creds.Password, ServerAddrs: addrs}, nil
	}

	creds, err := p.account.JoinCall(ctx, p.link, streamID)
	if err != nil {
		return provider.Credentials{}, err
	}
	cache.Store(creds)
	return provider.Credentials{
		User:        creds.Username,
		Pass:        creds.Password,
		ServerAddrs: vkauth.OrderAddrs(creds.ServerAddrs, streamID),
	}, nil
}

func (*Provider) IsAuthError(err error) bool { return vkauth.IsAuthError(err) }

func (p *Provider) HandleAuthError(streamID int) bool {
	cache := p.store.Get(streamID)
	cacheID := p.store.CacheID(streamID)
	count, invalidated := cache.RecordAuthError(time.Now().Unix())
	p.log.Warnf("[STREAM %d] [VK Auth] Auth error (cache=%d, count=%d/%d)", streamID, cacheID, count, vkauth.MaxCacheErrors)
	if invalidated {
		p.log.Warnf("[STREAM %d] [VK Auth] Credentials cache invalidated (cache=%d)", streamID, cacheID)
	}
	return invalidated
}

func (p *Provider) ResetErrors(streamID int) {
	p.store.Get(streamID).ResetErrors()
}

func (p *Provider) DropCredentials(streamID int) {
	if !p.store.Get(streamID).Invalidate() {
		return
	}
	p.log.Warnf("[STREAM %d] [VK Auth] Deallocate unconfirmed - credentials dropped (cache=%d)",
		streamID, p.store.CacheID(streamID))
}

func (p *Provider) BackoffUntilUnix() int64 { return p.account.BackoffUntilUnix() }

func (*Provider) Name() string { return "vk" }
