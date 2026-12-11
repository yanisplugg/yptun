package vkauth

import (
	"context"
	"errors"
	"fmt"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	fhttp "github.com/bogdanfinn/fhttp"
	"github.com/google/uuid"
	"github.com/samosvalishe/free-turn-proxy/internal/logx"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/browserprofile"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/personanet"
	"github.com/samosvalishe/free-turn-proxy/internal/randx"
)

const (
	defaultMinFetchInterval = 150 * time.Millisecond
	maxCascadeAttempts      = 4
)

type AccountConfig struct {
	Dialer               net.Dialer
	Platform             browserprofile.Platform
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

// Account инкапсулирует веб-сессию VK и производные токены (web_token, okAuthToken,
// okSessionKey). Один экземпляр разделяется всеми ссылками (multi-link) внутри сессии.
type Account struct {
	profile              browserprofile.Profile
	statePaths           []string
	keepStateOnExpire    bool
	waitForAuth          bool
	authWaitTimeout      time.Duration
	onAuthRequired       func()
	onCookiesUpdated     func(cookies string)
	onSessionInvalidated func()
	log                  logx.Logger

	ep          endpoints
	newClient   func() (httpDoer, error)
	nowFn       func() time.Time
	minInterval time.Duration

	backoffUntil atomic.Int64
	authPending  atomic.Bool

	// Иерархия блокировок: fetchMu (I/O и каскад) -> persistMu (запись файла) -> stateMu
	// (память кук и канал ожидания). SetSession/ClearSession не берут fetchMu.
	fetchMu      sync.Mutex
	lastFetch    time.Time
	httpClient   httpDoer
	observedGen  uint64
	webToken     string
	okAuthToken  string
	okSessionKey string
	okDeviceID   string
	autoCallLink string

	persistMu sync.Mutex

	stateMu       sync.Mutex
	cookies       *cookieStore
	ua            string
	sessionGen    uint64
	authWaitCh    chan struct{}
	authCancelled bool
}

func NewAccount(cfg AccountConfig) *Account {
	seed := cfg.FingerprintSeed
	if seed == "" {
		seed = randx.Hex(16)
	}
	profile := browserprofile.For(cfg.Platform, seed)
	timeout := cfg.AuthWaitTimeout
	if timeout <= 0 {
		timeout = DefaultAuthWaitTimeout
	}
	log := cfg.Log
	if log == nil {
		log = logx.Nop()
	}

	initial := cfg.Initial
	if strings.TrimSpace(initial.Cookies) == "" && len(cfg.StatePaths) > 0 {
		if loaded, ok := LoadSession(cfg.StatePaths); ok {
			initial = loaded
			log.Debugf("[VK Auth] Restored VK session from disk")
		}
	}

	dialer := cfg.Dialer
	a := &Account{
		profile:              profile,
		statePaths:           append([]string(nil), cfg.StatePaths...),
		keepStateOnExpire:    cfg.KeepStateOnExpire,
		waitForAuth:          cfg.WaitForAuth,
		authWaitTimeout:      timeout,
		onAuthRequired:       cfg.OnAuthRequired,
		onCookiesUpdated:     cfg.OnCookiesUpdated,
		onSessionInvalidated: cfg.OnSessionInvalidated,
		log:                  log,
		ep:                   defaultEndpoints(),
		newClient: func() (httpDoer, error) {
			return personanet.NewClient(profile, dialer)
		},
		nowFn:       time.Now,
		minInterval: defaultMinFetchInterval,
		cookies:     newCookieStore(initial.Cookies),
		ua:          sanitizeUA(initial.UserAgent),
		authWaitCh:  make(chan struct{}),
	}
	return a
}

// SetSession обновляет куки и UA, сохраняет на диск и будит ожидающий JoinCall.
func (a *Account) SetSession(cookies, ua string) error {
	parsed, err := ParseSessionInput(cookies)
	if err != nil {
		return err
	}
	if trimmedUA := sanitizeUA(ua); trimmedUA != "" {
		parsed.UserAgent = trimmedUA
	}

	a.persistMu.Lock()
	a.stateMu.Lock()
	a.cookies.setAll(parsed.Cookies)
	if parsed.UserAgent != "" {
		a.ua = parsed.UserAgent
	}
	persist := SessionData{Cookies: a.cookies.header(), UserAgent: a.ua}
	a.sessionGen++
	a.authCancelled = false
	a.stateMu.Unlock()

	if len(a.statePaths) > 0 && !SaveSession(a.statePaths, persist) {
		a.log.Warnf("[VK Auth] Failed to persist VK session (%v)", a.statePaths)
	}
	a.persistMu.Unlock()

	a.stateMu.Lock()
	a.signalAuthWaitLocked()
	a.stateMu.Unlock()
	return nil
}

// CancelAuth прерывает текущее ожидание входа пользователя.
func (a *Account) CancelAuth() {
	a.stateMu.Lock()
	a.authCancelled = true
	a.signalAuthWaitLocked()
	a.stateMu.Unlock()
}

// ClearSession очищает куки в памяти и удаляет файл сессии с диска.
func (a *Account) ClearSession() error {
	a.persistMu.Lock()
	defer a.persistMu.Unlock()

	a.stateMu.Lock()
	a.cookies.clear()
	a.ua = ""
	a.sessionGen++
	a.authCancelled = false
	a.stateMu.Unlock()
	if len(a.statePaths) > 0 {
		return ClearSession(a.statePaths)
	}
	return nil
}

func (a *Account) HasSession() bool {
	a.stateMu.Lock()
	defer a.stateMu.Unlock()
	return !a.cookies.empty()
}

func (a *Account) Cookies() string {
	a.stateMu.Lock()
	defer a.stateMu.Unlock()
	return a.cookies.header()
}

func (a *Account) AuthPending() bool {
	return a.authPending.Load()
}

func (a *Account) BackoffUntilUnix() int64 {
	return a.backoffUntil.Load()
}

func (a *Account) Close() {
	a.fetchMu.Lock()
	defer a.fetchMu.Unlock()
	if a.httpClient != nil {
		a.httpClient.CloseIdleConnections()
		a.httpClient = nil
	}
}

// SetDialer подменяет сетевой dialer (например, после инициализации DoH/protect)
// и сбрасывает текущий HTTP-клиент, чтобы новые соединения шли через новый dialer.
func (a *Account) SetDialer(d net.Dialer) {
	a.fetchMu.Lock()
	defer a.fetchMu.Unlock()
	a.resetClient()
	profile := a.profile
	a.newClient = func() (httpDoer, error) {
		return personanet.NewClient(profile, d)
	}
}

// JoinCall получает TURN-реквизиты для ссылки link, при необходимости обновляя
// протухшие токены по каскаду.
func (a *Account) JoinCall(ctx context.Context, link string, streamID int) (TurnCredentials, error) {
	a.fetchMu.Lock()
	defer a.fetchMu.Unlock()

	if err := ctx.Err(); err != nil {
		return TurnCredentials{}, err
	}
	if a.nowFn().Unix() < a.backoffUntil.Load() {
		return TurnCredentials{}, ErrVKRateLimit
	}
	if err := a.throttle(ctx); err != nil {
		return TurnCredentials{}, err
	}

	creds, err := a.joinWithCascade(ctx, link, streamID)
	if errors.Is(err, ErrVKRateLimit) {
		a.backoffUntil.Store(a.nowFn().Add(rateLimitBackoff).Unix())
	}
	if ctx.Err() == nil {
		a.lastFetch = a.nowFn()
	}
	return creds, err
}

func (a *Account) joinWithCascade(ctx context.Context, link string, streamID int) (TurnCredentials, error) {
	var lastErr error
	for attempt := range maxCascadeAttempts {
		a.syncSessionGen()

		client, err := a.ensureClient()
		if err != nil {
			return TurnCredentials{}, fmt.Errorf("init tls client: %w", err)
		}

		ua, err := a.ensureOKSession(ctx, client, streamID)
		if err != nil {
			if errors.Is(err, errWebTokenStale) {
				a.webToken, a.okAuthToken, a.okSessionKey = "", "", ""
				lastErr = err
				continue
			}
			if errors.Is(err, errOKAuthStale) {
				a.okAuthToken, a.okSessionKey = "", ""
				lastErr = err
				continue
			}
			if ctx.Err() == nil && !isTerminalVKError(err) {
				a.resetClient()
			}
			return TurnCredentials{}, err
		}

		targetLink := strings.TrimSpace(link)
		autoCreated := targetLink == "" || strings.EqualFold(targetLink, "auto")
		if autoCreated {
			if a.autoCallLink == "" {
				created, cerr := createVKCall(ctx, client, a.profile, a.ep, ua, a.webToken)
				if cerr != nil {
					if errors.Is(cerr, errWebTokenStale) {
						a.webToken, a.okAuthToken, a.okSessionKey = "", "", ""
						lastErr = cerr
						continue
					}
					if ctx.Err() == nil && !isTerminalVKError(cerr) {
						a.resetClient()
					}
					return TurnCredentials{}, cerr
				}
				a.autoCallLink = created
				a.log.Infof("[STREAM %d] [VK Auth] Auto-created VK call", streamID)
			}
			targetLink = a.autoCallLink
		}

		creds, err := joinConversation(ctx, client, a.profile, a.ep, ua, targetLink, a.okSessionKey, a.nowFn())
		if err == nil {
			a.log.Debugf("[STREAM %d] [VK Auth] TURN creds acquired (servers=%d, expires=%s)",
				streamID, len(creds.ServerAddrs), creds.ExpiresAt.Sub(a.nowFn()).Round(time.Second))
			return creds, nil
		}
		lastErr = err
		if autoCreated && (errors.Is(err, ErrInvalidJoinLink) || errors.Is(err, ErrCallFull)) && attempt < maxCascadeAttempts-1 {
			a.log.Debugf("[STREAM %d] [VK Auth] Auto-created call unavailable, creating a new one", streamID)
			a.autoCallLink = ""
			continue
		}
		if errors.Is(err, errOKSessionStale) && attempt < maxCascadeAttempts-1 {
			a.log.Debugf("[STREAM %d] [VK Auth] OK session stale, refreshing", streamID)
			a.okSessionKey = ""
			continue
		}
		if ctx.Err() == nil && !isTerminalVKError(err) {
			a.resetClient()
		}
		return TurnCredentials{}, err
	}
	return TurnCredentials{}, lastErr
}

func (a *Account) ensureOKSession(ctx context.Context, client httpDoer, streamID int) (string, error) {
	cookies, ua, gen := a.sessionSnapshot()
	if cookies == "" {
		if err := a.waitOrFailAuth(ctx, ErrSessionRequired); err != nil {
			return "", err
		}
		a.syncSessionGen()
		cookies, ua, gen = a.sessionSnapshot()
	}

	if a.webToken == "" {
		tok, err := a.mintWebTokenWithWait(ctx, client, streamID, cookies, ua, gen)
		if err != nil {
			return "", err
		}
		a.webToken = tok
		a.okAuthToken = ""
		a.okSessionKey = ""
		_, ua, _ = a.sessionSnapshot()
	}

	if a.okAuthToken == "" {
		tok, err := fetchCallToken(ctx, client, a.profile, a.ep, ua, a.webToken)
		if err != nil {
			return "", err
		}
		a.okAuthToken = tok
		a.okSessionKey = ""
	}

	if a.okSessionKey == "" {
		if a.okDeviceID == "" {
			a.okDeviceID = uuid.NewString()
		}
		sk, err := fetchOKSession(ctx, client, a.profile, a.ep, ua, a.okAuthToken, a.okDeviceID)
		if err != nil {
			return "", err
		}
		a.okSessionKey = sk
	}
	return ua, nil
}

func (a *Account) mintWebTokenWithWait(
	ctx context.Context,
	client httpDoer,
	streamID int,
	cookies, ua string,
	gen uint64,
) (string, error) {
	tok, setCookies, err := mintWebToken(ctx, client, a.profile, a.ep, cookies, ua)
	if err == nil {
		a.applyRotatedCookies(setCookies, gen)
		return tok, nil
	}
	if !errors.Is(err, ErrSessionExpired) {
		return "", err
	}

	// Если SetSession уже сменил поколение пока шёл запрос, не стираем свежую сессию.
	if a.invalidateCookiesIfGen(gen) {
		a.log.Warnf("[STREAM %d] [VK Auth] VK session rejected by login.vk.ru", streamID)
	}
	a.syncSessionGen()
	cookies, ua, gen = a.sessionSnapshot()
	if cookies == "" {
		if waitErr := a.waitOrFailAuth(ctx, ErrSessionExpired); waitErr != nil {
			return "", waitErr
		}
		a.syncSessionGen()
		cookies, ua, gen = a.sessionSnapshot()
	}

	tok, setCookies, err = mintWebToken(ctx, client, a.profile, a.ep, cookies, ua)
	if err != nil {
		if errors.Is(err, ErrSessionExpired) {
			a.invalidateCookiesIfGen(gen)
		}
		return "", err
	}
	a.applyRotatedCookies(setCookies, gen)
	return tok, nil
}

func (a *Account) waitOrFailAuth(ctx context.Context, reason error) error {
	if !a.waitForAuth {
		return reason
	}
	if err := ctx.Err(); err != nil {
		return err
	}

	a.stateMu.Lock()
	if !a.cookies.empty() {
		a.stateMu.Unlock()
		return nil
	}
	if a.authCancelled {
		a.stateMu.Unlock()
		return ErrAuthCancelled
	}
	waitCh := a.authWaitCh
	a.stateMu.Unlock()

	a.authPending.Store(true)
	defer a.authPending.Store(false)

	if a.onAuthRequired != nil {
		a.onAuthRequired()
	}
	a.log.Infof("[VK Auth] Waiting for VK account sign-in")

	timer := time.NewTimer(a.authWaitTimeout)
	defer timer.Stop()

	select {
	case <-waitCh:
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return fmt.Errorf("%w: timed out after %s", reason, a.authWaitTimeout)
	}

	a.stateMu.Lock()
	cancelled := a.authCancelled
	empty := a.cookies.empty()
	a.stateMu.Unlock()

	if cancelled {
		return ErrAuthCancelled
	}
	if empty {
		return reason
	}
	return nil
}

func (a *Account) applyRotatedCookies(setCookies []*fhttp.Cookie, expectedGen uint64) {
	if len(setCookies) == 0 {
		return
	}
	a.persistMu.Lock()
	a.stateMu.Lock()
	if a.sessionGen != expectedGen {
		a.stateMu.Unlock()
		a.persistMu.Unlock()
		return
	}
	changed := a.cookies.merge(setCookies, a.nowFn())
	if !changed {
		a.stateMu.Unlock()
		a.persistMu.Unlock()
		return
	}
	updated := a.cookies.header()
	persist := SessionData{Cookies: updated, UserAgent: a.ua}
	a.stateMu.Unlock()

	a.log.Debugf("[VK Auth] Merged rotated VK cookies")
	if len(a.statePaths) > 0 && !SaveSession(a.statePaths, persist) {
		a.log.Warnf("[VK Auth] Failed to persist rotated VK session (%v)", a.statePaths)
	}
	a.persistMu.Unlock()

	if a.onCookiesUpdated != nil {
		a.onCookiesUpdated(updated)
	}
}

func (a *Account) invalidateCookiesIfGen(expectedGen uint64) bool {
	a.persistMu.Lock()
	a.stateMu.Lock()
	if a.sessionGen != expectedGen {
		a.stateMu.Unlock()
		a.persistMu.Unlock()
		return false
	}
	a.cookies.clear()
	a.ua = ""
	a.sessionGen++
	a.stateMu.Unlock()

	if len(a.statePaths) > 0 && !a.keepStateOnExpire {
		_ = ClearSession(a.statePaths)
	}
	a.persistMu.Unlock()

	if a.onSessionInvalidated != nil {
		a.onSessionInvalidated()
	}
	return true
}

func (a *Account) sessionSnapshot() (cookies, ua string, gen uint64) {
	a.stateMu.Lock()
	defer a.stateMu.Unlock()
	return a.cookies.header(), a.ua, a.sessionGen
}

func (a *Account) syncSessionGen() {
	a.stateMu.Lock()
	gen := a.sessionGen
	a.stateMu.Unlock()
	if gen != a.observedGen {
		a.observedGen = gen
		a.webToken = ""
		a.okAuthToken = ""
		a.okSessionKey = ""
		a.autoCallLink = ""
	}
}

func (a *Account) signalAuthWaitLocked() {
	close(a.authWaitCh)
	a.authWaitCh = make(chan struct{})
}

func (a *Account) ensureClient() (httpDoer, error) {
	if a.httpClient != nil {
		return a.httpClient, nil
	}
	c, err := a.newClient()
	if err != nil {
		return nil, err
	}
	a.httpClient = c
	return c, nil
}

func (a *Account) resetClient() {
	if a.httpClient != nil {
		a.httpClient.CloseIdleConnections()
		a.httpClient = nil
	}
}

func (a *Account) throttle(ctx context.Context) error {
	if a.minInterval <= 0 || a.lastFetch.IsZero() {
		return nil
	}
	wait := a.minInterval - a.nowFn().Sub(a.lastFetch)
	if wait <= 0 {
		return nil
	}
	timer := time.NewTimer(wait)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}

func isTerminalVKError(err error) bool {
	return errors.Is(err, ErrInvalidJoinLink) ||
		errors.Is(err, ErrCallFull) ||
		errors.Is(err, ErrSessionRequired) ||
		errors.Is(err, ErrSessionExpired) ||
		errors.Is(err, ErrAuthCancelled)
}
