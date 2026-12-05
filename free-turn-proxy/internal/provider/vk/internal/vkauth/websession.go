package vkauth

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	neturl "net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	fhttp "github.com/bogdanfinn/fhttp"
	tlsclient "github.com/bogdanfinn/tls-client"
	"github.com/google/uuid"
	"github.com/samosvalishe/free-turn-proxy/internal/logx"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/browserprofile"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/personanet"
)

const (
	wsWebTokenURL = "https://login.vk.ru/?act=web_token"
	wsExecuteURL  = "https://api.vk.ru/method/execute?v=5.282&client_id=6287487"
	wsOKCallsURL  = "https://calls.okcdn.ru/fb.do"
	wsAppID       = "6287487"
	wsOKAppKey    = "CGMMEJLGDIHBABABA"
	wsCredTTL     = 9 * time.Minute
)

// WebSessionClient fetches VK TURN credentials using logged-in VK web-session cookies
// (`remixsid` / `vk.com` / `login.vk.ru` cookies) + optional User-Agent.
type WebSessionClient struct {
	cookies string
	ua      string
	dialer  net.Dialer
	profile browserprofile.Profile
	log     logx.Logger

	mu       sync.Mutex
	cached   map[string]cachedWebCreds
	deviceID string
}

type cachedWebCreds struct {
	user      string
	pass      string
	addrs     []string
	expiresAt time.Time
}

func NewWebSessionClient(cookies, ua string, dialer net.Dialer, profile browserprofile.Profile, log logx.Logger) *WebSessionClient {
	if log == nil {
		log = logx.Nop()
	}
	return &WebSessionClient{
		cookies:  strings.TrimSpace(cookies),
		ua:       strings.TrimSpace(ua),
		dialer:   dialer,
		profile:  profile,
		log:      log,
		cached:   make(map[string]cachedWebCreds),
		deviceID: uuid.NewString(),
	}
}

func (w *WebSessionClient) DropCredentials(link string) {
	w.mu.Lock()
	delete(w.cached, link)
	w.mu.Unlock()
}

func (w *WebSessionClient) GetCredentials(ctx context.Context, link string, streamID int) (string, string, []string, error) {
	w.mu.Lock()
	defer w.mu.Unlock()

	if c, ok := w.cached[link]; ok && time.Now().Before(c.expiresAt) && len(c.addrs) > 0 {
		return c.user, c.pass, append([]string(nil), c.addrs...), nil
	}

	client, err := personanet.NewClient(w.profile, w.dialer, tlsclient.NewCookieJar())
	if err != nil {
		return "", "", nil, fmt.Errorf("vk web session tls client: %w", err)
	}

	webToken, err := w.mintWebToken(ctx, client)
	if err != nil {
		return "", "", nil, err
	}
	okAuthToken, err := w.fetchCallToken(ctx, client, webToken)
	if err != nil {
		return "", "", nil, err
	}
	okSessionKey, err := w.fetchOKSession(ctx, client, okAuthToken)
	if err != nil {
		return "", "", nil, err
	}
	user, pass, addrs, expiresAt, err := w.joinConversation(ctx, client, link, okSessionKey)
	if err != nil {
		return "", "", nil, err
	}

	w.log.Debugf("[STREAM %d] [VK Auth] Web-session TURN creds acquired (servers=%d)", streamID, len(addrs))
	w.cached[link] = cachedWebCreds{
		user:      user,
		pass:      pass,
		addrs:     addrs,
		expiresAt: expiresAt,
	}
	return user, pass, append([]string(nil), addrs...), nil
}

func (w *WebSessionClient) postForm(ctx context.Context, client tlsclient.HttpClient, rawURL string, form neturl.Values, cookies string, dst any) error {
	parsed, err := neturl.Parse(rawURL)
	if err != nil {
		return err
	}
	req, err := fhttp.NewRequestWithContext(ctx, fhttp.MethodPost, rawURL, bytes.NewBufferString(form.Encode()))
	if err != nil {
		return err
	}
	req.Host = parsed.Host
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Accept", "*/*")
	req.Header.Set("Origin", "https://vk.ru")
	req.Header.Set("Referer", "https://vk.ru/")
	if cookies != "" {
		req.Header.Set("Cookie", cookies)
	}
	ua := w.ua
	if ua == "" {
		ua = w.profile.UserAgent
	}
	if ua != "" {
		req.Header.Set("User-Agent", ua)
	}

	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer func() { _ = resp.Body.Close() }()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("http %d from %s", resp.StatusCode, parsed.Hostname())
	}
	return json.Unmarshal(body, dst)
}

func (w *WebSessionClient) mintWebToken(ctx context.Context, client tlsclient.HttpClient) (string, error) {
	var out struct {
		Type string `json:"type"`
		Data struct {
			AccessToken string `json:"access_token"`
		} `json:"data"`
		ErrorInfo string `json:"error_info"`
	}
	form := neturl.Values{"version": {"1"}, "app_id": {wsAppID}}
	if err := w.postForm(ctx, client, wsWebTokenURL, form, w.cookies, &out); err != nil {
		return "", fmt.Errorf("vk web_token: %w", err)
	}
	if out.Type != "okay" || out.Data.AccessToken == "" {
		return "", fmt.Errorf("vk session expired or invalid (type=%q info=%q)", out.Type, out.ErrorInfo)
	}
	return out.Data.AccessToken, nil
}

func (w *WebSessionClient) fetchCallToken(ctx context.Context, client tlsclient.HttpClient, webToken string) (string, error) {
	var out struct {
		Response struct {
			Token string `json:"token"`
		} `json:"response"`
		Error *struct {
			Code int    `json:"error_code"`
			Msg  string `json:"error_msg"`
		} `json:"error"`
	}
	form := neturl.Values{
		"code":         {`return API.messages.getCallToken({"env":"production"});`},
		"access_token": {webToken},
	}
	if err := w.postForm(ctx, client, wsExecuteURL, form, "", &out); err != nil {
		return "", fmt.Errorf("vk getCallToken: %w", err)
	}
	if out.Error != nil {
		return "", fmt.Errorf("vk getCallToken error %d: %s", out.Error.Code, out.Error.Msg)
	}
	if out.Response.Token == "" {
		return "", fmt.Errorf("vk getCallToken: empty token")
	}
	return out.Response.Token, nil
}

func (w *WebSessionClient) fetchOKSession(ctx context.Context, client tlsclient.HttpClient, okAuthToken string) (string, error) {
	sd, err := json.Marshal(struct {
		Version       int     `json:"version"`
		DeviceID      string  `json:"device_id"`
		ClientVersion float64 `json:"client_version"`
		ClientType    string  `json:"client_type"`
		AuthToken     string  `json:"auth_token"`
	}{
		Version:       3,
		DeviceID:      w.deviceID,
		ClientVersion: 1.1,
		ClientType:    "SDK_JS",
		AuthToken:     okAuthToken,
	})
	if err != nil {
		return "", err
	}
	var out struct {
		SessionKey string `json:"session_key"`
		ErrorCode  int    `json:"error_code"`
		ErrorMsg   string `json:"error_msg"`
	}
	form := neturl.Values{
		"session_data":    {string(sd)},
		"method":          {"auth.anonymLogin"},
		"format":          {"JSON"},
		"application_key": {wsOKAppKey},
	}
	if err := w.postForm(ctx, client, wsOKCallsURL, form, "", &out); err != nil {
		return "", fmt.Errorf("vk ok anonymLogin: %w", err)
	}
	if out.SessionKey == "" {
		return "", fmt.Errorf("vk ok anonymLogin error %d: %s", out.ErrorCode, out.ErrorMsg)
	}
	return out.SessionKey, nil
}

func normalizeJoinLink(raw string) string {
	s := strings.TrimSpace(raw)
	if idx := strings.LastIndex(s, "/"); idx >= 0 {
		s = s[idx+1:]
	}
	if q := strings.IndexByte(s, '?'); q >= 0 {
		s = s[:q]
	}
	return strings.TrimSpace(s)
}

func (w *WebSessionClient) joinConversation(ctx context.Context, client tlsclient.HttpClient, link, sessionKey string) (string, string, []string, time.Time, error) {
	link = normalizeJoinLink(link)
	var out struct {
		TurnServer *struct {
			Username   string   `json:"username"`
			Credential string   `json:"credential"`
			URLs       []string `json:"urls"`
		} `json:"turn_server"`
		ErrorCode int    `json:"error_code"`
		ErrorMsg  string `json:"error_msg"`
	}
	form := neturl.Values{
		"joinLink":        {link},
		"isVideo":         {"false"},
		"protocolVersion": {"5"},
		"capabilities":    {"2F7F"},
		"method":          {"vchat.joinConversationByLink"},
		"format":          {"JSON"},
		"application_key": {wsOKAppKey},
		"session_key":     {sessionKey},
	}
	if err := w.postForm(ctx, client, wsOKCallsURL, form, "", &out); err != nil {
		return "", "", nil, time.Time{}, fmt.Errorf("vk vchat join: %w", err)
	}
	if out.ErrorCode != 0 {
		return "", "", nil, time.Time{}, fmt.Errorf("vk vchat join error %d: %s", out.ErrorCode, out.ErrorMsg)
	}
	if out.TurnServer == nil || out.TurnServer.Username == "" || out.TurnServer.Credential == "" {
		return "", "", nil, time.Time{}, fmt.Errorf("vk vchat join: missing turn_server")
	}
	addrs := make([]string, 0, len(out.TurnServer.URLs))
	for _, raw := range out.TurnServer.URLs {
		clean, _, _ := strings.Cut(strings.TrimSpace(raw), "?")
		addr := strings.TrimSpace(strings.TrimPrefix(strings.TrimPrefix(clean, "turn:"), "turns:"))
		if addr != "" {
			addrs = append(addrs, addr)
		}
	}
	if len(addrs) == 0 {
		return "", "", nil, time.Time{}, fmt.Errorf("vk vchat join: no turn urls")
	}
	exp := time.Now().Add(wsCredTTL)
	if expStr, _, ok := strings.Cut(out.TurnServer.Username, ":"); ok {
		if unixExp, err := strconv.ParseInt(expStr, 10, 64); err == nil && unixExp > 0 {
			candidate := time.Unix(unixExp, 0).Add(-30 * time.Second)
			if candidate.After(time.Now().Add(30 * time.Second)) {
				exp = candidate
			}
		}
	}
	return out.TurnServer.Username, out.TurnServer.Credential, addrs, exp, nil
}
