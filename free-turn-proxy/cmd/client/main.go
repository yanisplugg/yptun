package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"log"
	"os"
	"strings"

	"github.com/samosvalishe/free-turn-proxy/internal/clientid"
	"github.com/samosvalishe/free-turn-proxy/internal/config"
	"github.com/samosvalishe/free-turn-proxy/internal/logx"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk"
	"github.com/samosvalishe/free-turn-proxy/internal/proxy/tcprelay"
	"github.com/samosvalishe/free-turn-proxy/internal/proxy/udprelay"
	"github.com/samosvalishe/free-turn-proxy/internal/session"
	"github.com/samosvalishe/free-turn-proxy/internal/shutdown"
	"github.com/samosvalishe/free-turn-proxy/internal/sub"
	"github.com/samosvalishe/free-turn-proxy/internal/tunnel"
	"github.com/samosvalishe/free-turn-proxy/internal/wire/rtpopus"
)

// version is populated at build time via -ldflags "-X main.version=...".
var version = "dev"

func main() {
	args := resolveSubArgs(os.Args[1:])

	cfg, err := config.ParseClient(args, os.Stderr)
	if err != nil {
		if errors.Is(err, flag.ErrHelp) {
			os.Exit(0)
		}
		log.Fatalf("%v", err)
	}

	if cfg.Obf.GenKey {
		key, gerr := rtpopus.GenKeyHex()
		if gerr != nil {
			log.Fatalf("gen-obf-key: %v", gerr)
		}
		fmt.Println(key)
		return
	}

	logger := logx.New(cfg.Log.Debug)
	logger.Infof("Free Turn Proxy client version=%s", version)

	idPaths := clientid.DefaultPaths()
	id, persisted, err := clientid.Resolve(cfg.ClientID, idPaths)
	if err != nil {
		logger.Errorf("%v", err)
		os.Exit(1)
	}
	if !persisted {
		logger.Warnf("client ID не сохранён ни по одному пути (%v) - будет новым при следующем запуске", idPaths)
	}
	cfg.ClientID = id
	logger.Infof("Client ID: %s", cfg.ClientID)

	if cfg.Tunnel.Enabled() {
		logger.Warnf("ссылка содержит конфиг %s: CLI встроенный туннель не поднимает, запустите WireGuard/AmneziaWG отдельно", cfg.Tunnel.Mode)
		cfg.Tunnel.Mode = tunnel.ModeNone
	}

	var vkAccount *vk.Account
	if cfg.Provider.Name == config.ProviderVK {
		vkAccount, err = initVKAccount(cfg, logger)
		if err != nil {
			logger.Errorf("%v", err)
			os.Exit(1)
		}
	}

	ctx, stop := shutdown.Watch(context.Background(), logger)
	defer stop()

	sess, err := session.New(cfg, session.Deps{
		Logger:    logger,
		VKAccount: vkAccount,
	})
	if err != nil {
		logger.Errorf("%v", err)
		os.Exit(1)
	}

	if err := sess.Run(ctx); err != nil {
		logRunError(logger, err)
		os.Exit(1)
	}
}

func logRunError(logger logx.Logger, err error) {
	switch {
	case errors.Is(err, vk.ErrSessionExpired):
		logger.Errorf("сессия VK истекла или отклонена - обновите куки через VK_COOKIES или -vk-cookies-file: %v", err)
	case errors.Is(err, udprelay.ErrFatal) || errors.Is(err, tcprelay.ErrFatal):
		logger.Errorf("fatal: %v", err)
	default:
		logger.Errorf("%v", err)
	}
}

// initVKAccount загружает веб-сессию VK из -vk-cookies-file, VK_COOKIES или statedir.
func initVKAccount(cfg *config.Client, logger logx.Logger) (*vk.Account, error) {
	initial, statePaths, err := resolveVKSession(cfg.VK.CookiesFile, logger)
	if err != nil {
		return nil, err
	}
	return vk.NewAccount(vk.AccountConfig{
		Platform:          string(cfg.VK.Platform),
		FingerprintSeed:   cfg.ClientID,
		StatePaths:        statePaths,
		KeepStateOnExpire: cfg.VK.CookiesFile != "",
		Initial:           initial,
		Log:               logger,
	}), nil
}

func resolveVKSession(cookiesFile string, logger logx.Logger) (vk.SessionData, []string, error) {
	if cookiesFile != "" {
		s, err := vk.LoadSessionFile(cookiesFile)
		if err != nil {
			return vk.SessionData{}, nil, fmt.Errorf("vk session file %q: %w", cookiesFile, err)
		}
		return s, []string{cookiesFile}, nil
	}

	paths := vk.DefaultSessionPaths()
	if envCookies := strings.TrimSpace(os.Getenv("VK_COOKIES")); envCookies != "" {
		s, err := vk.ParseSessionInput(envCookies)
		if err != nil {
			return vk.SessionData{}, nil, fmt.Errorf("VK_COOKIES: %w", err)
		}
		if envUA := strings.TrimSpace(os.Getenv("VK_USER_AGENT")); envUA != "" && !strings.ContainsAny(envUA, "\r\n") {
			s.UserAgent = envUA
		}
		if !vk.SaveSession(paths, s) {
			logger.Warnf("сессия VK не сохранена на диск (%v)", paths)
		}
		return s, paths, nil
	}

	s, ok := vk.LoadSession(paths)
	if !ok {
		return vk.SessionData{}, nil, fmt.Errorf(
			"сессия VK не найдена: задайте переменную окружения VK_COOKIES или флаг -vk-cookies-file (куки из браузера с vk.ru)",
		)
	}
	return s, paths, nil
}

// resolveSubArgs подтягивает URI из подписки до парсинга флагов, чтобы валидация видела peer.
func resolveSubArgs(args []string) []string {
	subURL := config.PeekSubURL(args)
	if subURL == "" {
		return args
	}
	sub.SetLogger(logx.New(false))
	s, err := sub.Fetch(context.Background(), subURL)
	if err != nil {
		log.Fatalf("failed to fetch subscription: %v", err)
	}
	if len(s.Nodes) == 0 || s.Nodes[0].URI == nil {
		log.Fatalf("no nodes found in subscription")
	}
	return append(args, s.Nodes[0].URI.String())
}
