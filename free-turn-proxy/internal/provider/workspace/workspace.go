package workspace

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/pion/stun/v4"
	"github.com/samosvalishe/free-turn-proxy/internal/captchasolver"
	"github.com/samosvalishe/free-turn-proxy/internal/namegen"
	"github.com/samosvalishe/free-turn-proxy/internal/provider"
)

const InviteHost = "calls.myteam.mail.ru"

const retryDelay = 2 * time.Second

var errTemporaryRequest = errors.New("temporary WorkSpace request failure")

func IsInvite(link string) bool {
	u, err := url.Parse(link)
	return err == nil && u.Scheme == "https" && strings.EqualFold(u.Hostname(), InviteHost)
}

type Provider struct {
	client    *http.Client
	code      string
	guestName string
	udp       bool
	mu        sync.Mutex
	cached    provider.Credentials
	expires   time.Time
	terminal  error
	retryAt   time.Time
	retryErr  error
	solver    captchasolver.Solver
}

func New(link string, dialer net.Dialer, udp bool) (*Provider, error) {
	code, err := InviteCode(link)
	if err != nil {
		return nil, err
	}
	return &Provider{code: code, guestName: namegen.Generate(), udp: udp, client: &http.Client{
		Timeout:       12 * time.Second,
		Transport:     &http.Transport{DialContext: dialer.DialContext},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}, nil
}

func InviteCode(link string) (string, error) {
	u, err := url.Parse(link)
	if err != nil || u.Scheme != "https" || !strings.EqualFold(u.Host, InviteHost) || u.User != nil {
		return "", errors.New("VK WorkSpace: invalid guest link")
	}
	code, ok := strings.CutPrefix(u.Path, "/join/")
	if !ok || code == "" || strings.ContainsFunc(code, func(r rune) bool {
		switch {
		case r >= 'a' && r <= 'z', r >= 'A' && r <= 'Z', r >= '0' && r <= '9', r == '-', r == '_':
			return false
		default:
			return true
		}
	}) {
		return "", errors.New("VK WorkSpace: invalid guest invite code")
	}
	return code, nil
}

func (p *Provider) Close() { p.client.CloseIdleConnections() }

func (p *Provider) GetCredentials(ctx context.Context, _ int) (provider.Credentials, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if err := ctx.Err(); err != nil {
		return provider.Credentials{}, err
	}
	if p.terminal != nil {
		return provider.Credentials{}, p.terminal
	}
	now := time.Now()
	if now.Before(p.expires) {
		return p.cached, nil
	}
	if now.Before(p.retryAt) {
		return provider.Credentials{}, p.retryErr
	}
	cred, err := p.join(ctx)
	if err != nil {
		if ctx.Err() != nil {
			return provider.Credentials{}, ctx.Err()
		}
		err = fmt.Errorf("VK WorkSpace: %w", err)
		if errors.Is(err, errTemporaryRequest) {
			// Failed refreshes are shared across streams, just like credentials.
			p.retryAt = time.Now().Add(retryDelay)
			p.retryErr = err
			return provider.Credentials{}, err
		}
		p.terminal = errors.Join(provider.ErrFatalNoStreams, err)
		return provider.Credentials{}, p.terminal
	}
	p.retryAt = time.Time{}
	p.retryErr = nil
	p.cached = cred
	p.expires = time.Now().Add(8 * time.Minute)
	return cred, nil
}

func (*Provider) Name() string            { return "vk-workspace" }
func (*Provider) BackoffUntilUnix() int64 { return 0 }
func (*Provider) ResetErrors(int)         {}
func (*Provider) IsAuthError(err error) bool {
	var e *stun.TurnError
	if !errors.As(err, &e) {
		return false
	}
	switch e.ErrorCodeAttr.Code {
	case stun.CodeUnauthorized, stun.CodeWrongCredentials, stun.CodeStaleNonce:
		return true
	}
	return false
}
func (p *Provider) HandleAuthError(id int) bool { p.DropCredentials(id); return true }
func (p *Provider) DropCredentials(int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.cached = provider.Credentials{}
	p.expires = time.Time{}
}

// SetCaptchaSolver installs the automatic handler before the provider starts.
func (p *Provider) SetCaptchaSolver(solver captchasolver.Solver) { p.solver = solver }
