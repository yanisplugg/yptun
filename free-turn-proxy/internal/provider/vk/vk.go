package vk

import (
	"context"
	"fmt"
	"net"

	"github.com/samosvalishe/free-turn-proxy/internal/logx"
	"github.com/samosvalishe/free-turn-proxy/internal/provider"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/browserprofile"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/captcha"
	manualcaptcha "github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/captcha/manual"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/vkauth"
	"github.com/samosvalishe/free-turn-proxy/internal/statedir"
)

type Config struct {
	Link            string
	Dialer          net.Dialer
	ManualOnly      bool
	AdvancedCaptcha bool
	PowCapture      PowCaptureFunc
	Platform        string
	StreamsPerCache int
	StreamsAlive    func() int32
	Credentials     []vkauth.VKCredentials
	FingerprintSeed string
	StatePaths      []string
	Cookies         string
	UserAgent       string
	Log             logx.Logger
	Debug           bool
}

// ManualSolverFunc определяет сигнатуру функции для интерактивного решения капчи.
type ManualSolverFunc = vkauth.ManualSolveFunc
type PowCaptureFunc = vkauth.PowCaptureFunc

type Provider struct {
	link string
	auth *vkauth.Client
	ws   *vkauth.WebSessionClient
}

// New создаёт провайдер авторизации VK.
func New(cfg Config, solver ManualSolverFunc) (*Provider, error) {
	if cfg.Link == "" {
		return nil, fmt.Errorf("vk: empty Link")
	}
	captcha.SetLogger(cfg.Log)
	manualcaptcha.SetLogger(cfg.Log)
	manualcaptcha.SetDebug(cfg.Debug)
	profile := browserprofile.PlatformFromString(cfg.Platform)
	auth := vkauth.New(vkauth.Config{
		Credentials:     cfg.Credentials,
		Dialer:          cfg.Dialer,
		ManualOnly:      cfg.ManualOnly,
		AdvancedCaptcha: cfg.AdvancedCaptcha,
		Platform:        profile,
		StreamsPerCache: cfg.StreamsPerCache,
		StreamsAlive:    cfg.StreamsAlive,
		ManualSolver:    solver,
		PowCapture:      cfg.PowCapture,
		FingerprintSeed: cfg.FingerprintSeed,
		StatePaths:      cfg.StatePaths,
		Log:             cfg.Log,
	})
	var ws *vkauth.WebSessionClient
	if cfg.Cookies != "" {
		ws = vkauth.NewWebSessionClient(cfg.Cookies, cfg.UserAgent, cfg.Dialer, browserprofile.For(profile, browserprofile.Identity{Seed: cfg.FingerprintSeed}), cfg.Log)
	}
	return &Provider{link: cfg.Link, auth: auth, ws: ws}, nil
}

func DefaultStatePaths() []string { return statedir.Paths(vkauth.PersonaStateFile) }

func (p *Provider) GetCredentials(ctx context.Context, streamID int) (provider.Credentials, error) {
	if p.ws != nil {
		user, pass, addrs, err := p.ws.GetCredentials(ctx, p.link, streamID)
		if err != nil {
			return provider.Credentials{}, err
		}
		return provider.Credentials{User: user, Pass: pass, ServerAddrs: addrs}, nil
	}
	user, pass, addrs, err := p.auth.GetCredentials(ctx, p.link, streamID)
	if err != nil {
		return provider.Credentials{}, err
	}
	return provider.Credentials{User: user, Pass: pass, ServerAddrs: addrs}, nil
}

func (p *Provider) IsAuthError(err error) bool { return p.auth.IsAuthError(err) }

func (p *Provider) HandleAuthError(streamID int) bool { return p.auth.HandleAuthError(streamID) }

func (p *Provider) ResetErrors(streamID int) { p.auth.ResetErrors(streamID) }

func (p *Provider) DropCredentials(streamID int) {
	if p.ws != nil {
		p.ws.DropCredentials(p.link)
	}
	p.auth.DropCredentials(streamID)
}

func (p *Provider) BackoffUntilUnix() int64 { return p.auth.BackoffUntilUnix() }

func (*Provider) Name() string { return "vk" }

func DefaultManualSolver(ctx context.Context, e *captcha.Error, d net.Dialer, p browserprofile.Profile) (string, error) {
	if e.RedirectURI == "" {
		return "", fmt.Errorf("no redirect_uri")
	}
	unlock, err := lockCaptchaPage(ctx)
	if err != nil {
		return "", err
	}
	defer unlock()
	return manualcaptcha.SolveViaProxy(ctx, e.RedirectURI, d, p)
}
