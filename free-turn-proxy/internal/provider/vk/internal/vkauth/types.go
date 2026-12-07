// Package vkauth реализует авторизацию под учётной записью VK и получение
// TURN-реквизитов для звонков VK Calls (цепочка web_token -> getCallToken ->
// auth.anonymLogin v3 -> vchat.joinConversationByLink).
package vkauth

import (
	"errors"
	"time"

	"github.com/samosvalishe/free-turn-proxy/internal/provider"
)

// SessionData - веб-сессия VK для выпуска привилегированного токена.
type SessionData struct {
	Cookies   string `json:"cookies"`
	UserAgent string `json:"ua,omitempty"`
}

type TurnCredentials struct {
	Username    string
	Password    string
	ServerAddrs []string
	ExpiresAt   time.Time
	Link        string
}

const (
	// SessionFile - имя файла с сохранённой веб-сессией VK в statedir.
	SessionFile = "vk_session.json"

	CredentialLifetime     = 10 * time.Minute
	CacheSafetyMargin      = 60 * time.Second
	MinCredentialTTL       = 1 * time.Minute
	MaxCacheErrors         = 3
	ErrorWindow            = 10 * time.Second
	DefaultStreamsPerCache = 12
	DefaultAuthWaitTimeout = 5 * time.Minute
	rateLimitBackoff       = 30 * time.Second
)

var (
	ErrSessionRequired = errors.Join(provider.ErrFatalNoStreams, errors.New("VK_SESSION_REQUIRED"))
	ErrSessionExpired  = errors.Join(provider.ErrFatalNoStreams, errors.New("VK_SESSION_EXPIRED"))
	ErrAuthCancelled   = errors.Join(provider.ErrFatalNoStreams, errors.New("VK_AUTH_CANCELLED"))
	ErrInvalidJoinLink = errors.Join(provider.ErrFatalNoStreams, errors.New("INVALID_JOIN_LINK"))
	ErrCallFull        = errors.Join(provider.ErrFatalNoStreams, errors.New("CALL_FULL"))
	ErrVKRateLimit     = errors.Join(provider.ErrBackoffActive, errors.New("VK rate limit"))

	errWebTokenStale  = errors.New("web token stale")
	errOKAuthStale    = errors.New("ok auth token stale")
	errOKSessionStale = errors.New("ok session stale")
)
