// Package ktalk is the auth provider for Kontur Talk, a stock Jitsi stack
// behind the service's own guest-session API. A room link is
// https://<space>.ktalk.ru/<room>; a guest needs no account: one context call,
// one session call and one room lookup give the Jitsi conference id and the
// session token the signalling WebSocket asks for. The token is short-lived,
// so every join runs the path again.
//
// The credentials feed the Jitsi engine: URL is the space host, Token the
// guest session token, Extra["room"] the conference id (the MUC room),
// Extra["signal"] the whole signalling URL and Extra["frame"] the frame
// format the bridge channel speaks.
//
// ai-generated: the whole package.
package ktalk

import (
	"context"
	crand "crypto/rand"
	"fmt"
	"math/big"
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"regexp"
	"strings"

	"github.com/openlibrecommunity/olcrtc/internal/auth"
	"github.com/openlibrecommunity/olcrtc/internal/protect"
)

const (
	// CredentialKeyRoom is the Extra key the Jitsi engine reads the MUC room from.
	CredentialKeyRoom = "room"
	// CredentialKeySignal is the Extra key that carries the signalling URL of
	// the guest session, token included.
	CredentialKeySignal = "signal"
	// CredentialKeyFrame is the Extra key that names the frame format.
	CredentialKeyFrame = "frame"
	// FrameSequenced is the frame format of a Kontur Talk session.
	FrameSequenced = "seq1"

	domainSuffix  = ".ktalk.ru"
	defaultNick   = "Guest"
	maxNameRunes  = 64
	secretLen     = 15
	secretAlpha   = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
	signalPath    = "/jitsi/xmpp-websocket"
	spaceMask     = "<space>"
	roomMask      = "<room>"
	pathContext   = "/api/context"
	pathSession   = "/api/authorize/session"
	pathRoomsBase = "/api/rooms/"
)

var (
	roomRE  = regexp.MustCompile(`^[A-Za-z0-9_-]{3,64}$`)
	labelRE = regexp.MustCompile(`^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$`)
	tokenRE = regexp.MustCompile(`^[A-Za-z0-9._~+/=-]{8,512}$`)
)

// withheld is an error whose text has the space and the room taken out, and
// whose chain is the original's.
type withheld struct {
	msg string
	err error
}

func (w *withheld) Error() string { return w.msg }
func (w *withheld) Unwrap() error { return w.err }

// withhold masks the host, its label and the room in err's text.
func withhold(err error, host, room string) error {
	if err == nil {
		return nil
	}
	label := strings.TrimSuffix(host, domainSuffix)
	msg := strings.NewReplacer(host, spaceMask, strings.ToUpper(host), spaceMask,
		label, spaceMask, room, roomMask).Replace(err.Error())
	return &withheld{msg: msg, err: err}
}

// Provider is the Kontur Talk auth provider. apiBase overrides the scheme and
// host the three calls go to; only tests set it. The signalling URL is always
// built on the link's own host.
type Provider struct {
	apiBase string
}

// New returns a Kontur Talk auth provider.
func New() Provider { return Provider{} }

// Engine reports which engine consumes credentials from this provider.
func (Provider) Engine() string { return "jitsi" }

// DefaultServiceURL is empty: every space has its own host, named by the link.
func (Provider) DefaultServiceURL() string { return "" }

// Issue runs the guest path for the room link in cfg.RoomURL.
func (p Provider) Issue(ctx context.Context, cfg auth.Config) (auth.Credentials, error) {
	host, room, err := parseLink(cfg.RoomURL)
	if err != nil {
		return auth.Credentials{}, err
	}
	creds, err := p.guest(ctx, cfg, host, room)
	if err != nil {
		return auth.Credentials{}, withhold(err, host, room)
	}
	return creds, nil
}

func (p Provider) guest(ctx context.Context, cfg auth.Config, host, room string) (auth.Credentials, error) {
	base := "https://" + host
	if p.apiBase != "" {
		base = strings.TrimRight(p.apiBase, "/")
	}
	resolver := cfg.Resolver
	if resolver == nil {
		resolver = protect.NewResolver(cfg.DNSServer)
	}
	client := *protect.NewHTTPClient(resolver)
	jar, jarErr := cookiejar.New(nil)
	if jarErr != nil {
		return auth.Credentials{}, fmt.Errorf("%w: cookie jar: %w", ErrUnreachable, jarErr)
	}
	client.Jar = jar
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	c := &caller{client: &client, base: base, origin: "https://" + host}

	err := c.do(ctx, callContext, http.MethodGet, pathContext, "", nil, nil)
	if err != nil {
		return auth.Credentials{}, err
	}
	secret, err := newSecret()
	if err != nil {
		return auth.Credentials{}, err
	}
	var sess struct {
		Token string `json:"token"`
	}
	err = c.do(ctx, callSession, http.MethodPost, pathSession, "", map[string]any{
		"name": guestName(cfg.Name), "anonymousSecret": secret, "consentOnCreate": true,
	}, &sess)
	if err != nil {
		return auth.Credentials{}, err
	}
	if !tokenRE.MatchString(sess.Token) {
		if sess.Token == "" {
			return auth.Credentials{}, fmt.Errorf("%w: session: %w", ErrUnreachable, errBadAnswer)
		}
		return auth.Credentials{}, fmt.Errorf("%w: session: %w", ErrUnreachable, errBadToken)
	}
	var info struct {
		AllowAnonymous *bool  `json:"allowAnonymous"` //nolint:tagliatelle // the service's own field names
		ConferenceID   string `json:"conferenceId"`   //nolint:tagliatelle // the service's own field names
	}
	err = c.do(ctx, callRoom, http.MethodGet, pathRoomsBase+url.PathEscape(room), "Session "+sess.Token, nil, &info)
	if err != nil {
		return auth.Credentials{}, err
	}
	if info.AllowAnonymous != nil && !*info.AllowAnonymous {
		return auth.Credentials{}, fmt.Errorf("%w: room does not allow anonymous guests", ErrGuestsRefused)
	}
	if info.ConferenceID == "" {
		return auth.Credentials{}, fmt.Errorf("%w: room: %w", ErrUnreachable, errBadAnswer)
	}

	return auth.Credentials{
		URL:   host,
		Token: sess.Token,
		Extra: map[string]string{
			CredentialKeyRoom:   info.ConferenceID,
			CredentialKeySignal: "wss://" + host + signalPath + "?sessionToken=" + url.QueryEscape(sess.Token),
			CredentialKeyFrame:  FrameSequenced,
		},
	}, nil
}

// guestName is the display name, "Guest" when empty, cut to 64 runes.
func guestName(name string) string {
	if name == "" {
		return defaultNick
	}
	if r := []rune(name); len(r) > maxNameRunes {
		return string(r[:maxNameRunes])
	}
	return name
}

// parseLink splits [https://]<label>.ktalk.ru/<room> into host and room.
func parseLink(raw string) (string, string, error) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "", "", auth.ErrRoomIDRequired
	}
	// A scheme is what precedes "://" with no '/', '?' or '#' before it: a URL
	// in the query or the fragment is part of the dropped tail.
	if i := strings.Index(raw, "://"); i >= 0 && !strings.ContainsAny(raw[:i], "/?#") {
		if !strings.EqualFold(raw[:i], "https") {
			return "", "", ErrInvalidRoomURL
		}
		raw = raw[i+3:]
	}
	u, perr := url.Parse("https://" + raw)
	if perr != nil || u.User != nil || u.Port() != "" || u.Host != u.Hostname() {
		return "", "", ErrInvalidRoomURL
	}
	host := strings.ToLower(u.Hostname())
	label, ok := strings.CutSuffix(host, domainSuffix)
	room := strings.TrimPrefix(strings.TrimSuffix(u.Path, "/"), "/")
	if !ok || !labelRE.MatchString(label) || !roomRE.MatchString(room) {
		return "", "", ErrInvalidRoomURL
	}
	return host, room, nil
}

func newSecret() (string, error) {
	out := make([]byte, secretLen)
	limit := big.NewInt(int64(len(secretAlpha)))
	for i := range out {
		n, err := crand.Int(crand.Reader, limit)
		if err != nil {
			return "", fmt.Errorf("%w: secret: %w", ErrUnreachable, err)
		}
		out[i] = secretAlpha[n.Int64()]
	}
	return string(out), nil
}
