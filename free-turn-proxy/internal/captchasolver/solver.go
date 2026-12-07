// Package captchasolver connects the preserved CAPTCHA implementation to its WebView host.
package captchasolver

import (
	"context"
	"errors"
	"net"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/samosvalishe/free-turn-proxy/internal/captcha"
	"github.com/samosvalishe/free-turn-proxy/internal/captcha/browserprofile"
	"github.com/samosvalishe/free-turn-proxy/internal/captcha/manual"
	"github.com/samosvalishe/free-turn-proxy/internal/captcha/personanet"
	"github.com/samosvalishe/free-turn-proxy/internal/logx"
)

type Solver func(context.Context, map[string]any) (string, error)

var pageQueue = make(chan struct{}, 1)
var configure sync.Once

func New(dialer net.Dialer, platform, seed string, logger logx.Logger, show func(string), hide func()) Solver {
	logger = logx.OrNop(logger)
	profile := browserprofile.For(browserprofile.PlatformFromString(platform), browserprofile.Identity{Seed: seed})
	return func(ctx context.Context, fields map[string]any) (string, error) {
		challenge := captcha.ParseError(fields)
		if challenge == nil || !challenge.IsCaptcha() {
			return "", errors.New("CAPTCHA challenge is incomplete")
		}
		u, err := url.Parse(challenge.RedirectURI)
		if err != nil || u.Scheme != "https" || u.User != nil || !allowedHost(u.Hostname()) {
			return "", errors.New("CAPTCHA redirect is outside the VK service")
		}
		select {
		case pageQueue <- struct{}{}:
		case <-ctx.Done():
			return "", ctx.Err()
		}
		defer func() { <-pageQueue }()
		configure.Do(func() {
			captcha.SetLogger(logger)
			manual.SetLogger(logger)
		})
		client, err := personanet.NewClient(profile, dialer, personanet.NewCookieJar())
		if err != nil {
			return "", errors.New("CAPTCHA client initialization failed")
		}
		defer client.CloseIdleConnections()
		if show == nil {
			return "", errors.New("automatic CAPTCHA WebView host is unavailable")
		}
		if hide != nil {
			defer hide()
		}
		logger.Infof("[Captcha] automatic WebView handler started")
		captureCtx, cancel := context.WithTimeout(ctx, 30*time.Second)
		pow, err := manual.CapturePowViaProxyWithPresenter(captureCtx, challenge.RedirectURI, dialer, profile, show)
		cancel()
		if err != nil {
			return "", errors.New("automatic CAPTCHA WebView capture failed")
		}
		token, err := captcha.SolveWithBrowserPow(ctx, challenge, 1, client, profile, logger, pow)
		if err != nil {
			return "", errors.New("automatic CAPTCHA verification failed")
		}
		if token == "" {
			return "", errors.New("CAPTCHA service returned no confirmation")
		}
		logger.Infof("[Captcha] service accepted verification")
		return token, nil
	}
}

func allowedHost(host string) bool {
	for _, suffix := range []string{"vk.com", "vk.ru", "ok.ru", "okcdn.ru", "myteam.mail.ru", "vmailru.net"} {
		if host == suffix || strings.HasSuffix(host, "."+suffix) {
			return true
		}
	}
	return false
}
