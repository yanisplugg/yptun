package vkauth

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	neturl "net/url"
	"strconv"
	"strings"
	"time"

	fhttp "github.com/bogdanfinn/fhttp"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk/internal/browserprofile"
)

const (
	//nolint:gosec // публичный endpoint авторизации VK, не секрет
	defaultWebTokenURL   = "https://login.vk.ru/?act=web_token"
	defaultExecuteURL    = "https://api.vk.ru/method/execute?v=5.282&client_id=6287487"
	defaultCallsStartURL = "https://api.vk.ru/method/calls.start?v=5.199"
	defaultOKCallsURL    = "https://calls.okcdn.ru/fb.do"

	vkWebTokenAppID = "6287487"
	okCallsAppKey   = "CGMMEJLGDIHBABABA"

	maxResponseBytes = 1 << 20
)

type httpDoer interface {
	Do(req *fhttp.Request) (*fhttp.Response, error)
	CloseIdleConnections()
}

type endpoints struct {
	webToken        string
	execute         string
	callsStart      string
	okCalls         string
	checkCookieHost func(string) bool
}

func defaultEndpoints() endpoints {
	return endpoints{
		webToken:        defaultWebTokenURL,
		execute:         defaultExecuteURL,
		callsStart:      defaultCallsStartURL,
		okCalls:         defaultOKCallsURL,
		checkCookieHost: isVKHost,
	}
}

type callsStartResp struct {
	Response struct {
		JoinLink string `json:"join_link"`
	} `json:"response"`
	Error *vkAPIError `json:"error"`
}

type webTokenResp struct {
	Type string `json:"type"`
	Data struct {
		AccessToken string `json:"access_token"`
	} `json:"data"`
	ErrorInfo string `json:"error_info"`
}

type vkAPIError struct {
	Code int    `json:"error_code"`
	Msg  string `json:"error_msg"`
}

type executeCallTokenResp struct {
	Response struct {
		Token string `json:"token"`
	} `json:"response"`
	Error *vkAPIError `json:"error"`
}

type okSessionData struct {
	Version       int     `json:"version"`
	DeviceID      string  `json:"device_id"`
	ClientVersion float64 `json:"client_version"`
	ClientType    string  `json:"client_type"`
	AuthToken     string  `json:"auth_token"`
}

type okLoginResp struct {
	SessionKey string `json:"session_key"`
	ErrorCode  int    `json:"error_code"`
	ErrorMsg   string `json:"error_msg"`
}

type okJoinResp struct {
	TurnServer *struct {
		Username   string   `json:"username"`
		Credential string   `json:"credential"`
		URLs       []string `json:"urls"`
	} `json:"turn_server"`
	ErrorCode int    `json:"error_code"`
	ErrorMsg  string `json:"error_msg"`
}

// postForm отправляет x-www-form-urlencoded POST. Заголовок Cookie передаётся только
// при непустом cookies (шаг 0 на login.vk.ru) и никогда не утекает на api.vk.ru/okcdn.ru.
func postForm(
	ctx context.Context,
	client httpDoer,
	profile browserprofile.Profile,
	overrideUA string,
	rawURL string,
	form neturl.Values,
	cookies string,
	checkCookieHost func(string) bool,
	dst any,
) ([]*fhttp.Cookie, error) {
	parsed, err := neturl.Parse(rawURL)
	if err != nil {
		return nil, fmt.Errorf("parse URL: %w", err)
	}
	req, err := fhttp.NewRequestWithContext(ctx, fhttp.MethodPost, rawURL, bytes.NewBufferString(form.Encode()))
	if err != nil {
		return nil, err
	}
	req.Host = parsed.Host
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Accept", "*/*")
	req.Header.Set("Origin", "https://vk.ru")
	req.Header.Set("Referer", "https://vk.ru/")
	fetchSite := "same-site"
	if !isVKHost(parsed.Hostname()) {
		fetchSite = "cross-site"
	}
	req.Header.Set("Sec-Fetch-Site", fetchSite)
	req.Header.Set("Sec-Fetch-Mode", "cors")
	req.Header.Set("Sec-Fetch-Dest", "empty")
	if cookies != "" {
		req.Header.Set("Cookie", cookies)
	}
	browserprofile.ApplyFhttp(req, profile, overrideUA)

	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer func() { _ = resp.Body.Close() }()

	var setCookies []*fhttp.Cookie
	if checkCookieHost != nil && checkCookieHost(parsed.Hostname()) {
		setCookies = filterCookiesForHost(resp.Cookies(), parsed.Hostname())
	}

	body, err := io.ReadAll(io.LimitReader(resp.Body, maxResponseBytes))
	if err != nil {
		return setCookies, err
	}
	if resp.StatusCode == fhttp.StatusTooManyRequests {
		return setCookies, fmt.Errorf("%w (http 429 from %s)", ErrVKRateLimit, parsed.Hostname())
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return setCookies, fmt.Errorf("http %d from %s", resp.StatusCode, parsed.Hostname())
	}
	if err := json.Unmarshal(body, dst); err != nil {
		return setCookies, fmt.Errorf("decode response from %s: %w", parsed.Hostname(), err)
	}
	return setCookies, nil
}

func mintWebToken(
	ctx context.Context,
	client httpDoer,
	profile browserprofile.Profile,
	ep endpoints,
	cookies, ua string,
) (string, []*fhttp.Cookie, error) {
	form := neturl.Values{
		"version": {"1"},
		"app_id":  {vkWebTokenAppID},
	}
	var out webTokenResp
	setCookies, err := postForm(ctx, client, profile, ua, ep.webToken, form, cookies, ep.checkCookieHost, &out)
	if err != nil {
		return "", setCookies, fmt.Errorf("web_token: %w", err)
	}
	if out.Type != "okay" || out.Data.AccessToken == "" {
		if isRateLimitText(out.ErrorInfo) {
			return "", setCookies, fmt.Errorf("%w (type=%q info=%q)", ErrVKRateLimit, out.Type, out.ErrorInfo)
		}
		return "", setCookies, fmt.Errorf("%w (type=%q info=%q)", ErrSessionExpired, out.Type, out.ErrorInfo)
	}
	return out.Data.AccessToken, setCookies, nil
}

func fetchCallToken(
	ctx context.Context,
	client httpDoer,
	profile browserprofile.Profile,
	ep endpoints,
	ua, webToken string,
) (string, error) {
	form := neturl.Values{
		"code":         {`return API.messages.getCallToken({"env":"production"});`},
		"access_token": {webToken},
	}
	var out executeCallTokenResp
	if _, err := postForm(ctx, client, profile, ua, ep.execute, form, "", nil, &out); err != nil {
		return "", fmt.Errorf("getCallToken: %w", err)
	}
	if out.Error != nil {
		switch out.Error.Code {
		case 5, 1116:
			return "", fmt.Errorf("%w (code=%d)", errWebTokenStale, out.Error.Code)
		case 6, 29:
			return "", fmt.Errorf("%w (code=%d)", ErrVKRateLimit, out.Error.Code)
		default:
			return "", fmt.Errorf("getCallToken API error %d: %s", out.Error.Code, out.Error.Msg)
		}
	}
	if out.Response.Token == "" {
		return "", fmt.Errorf("%w (empty response token)", errWebTokenStale)
	}
	return out.Response.Token, nil
}

func createVKCall(
	ctx context.Context,
	client httpDoer,
	profile browserprofile.Profile,
	ep endpoints,
	ua, webToken string,
) (string, error) {
	callsStartURL := ep.callsStart
	if callsStartURL == "" {
		callsStartURL = defaultCallsStartURL
	}
	form := neturl.Values{
		"access_token": {webToken},
	}
	var out callsStartResp
	if _, err := postForm(ctx, client, profile, ua, callsStartURL, form, "", nil, &out); err != nil {
		return "", fmt.Errorf("calls.start: %w", err)
	}
	if out.Error != nil {
		switch out.Error.Code {
		case 5, 1116:
			return "", fmt.Errorf("%w (code=%d)", errWebTokenStale, out.Error.Code)
		case 6, 29:
			return "", fmt.Errorf("%w (code=%d)", ErrVKRateLimit, out.Error.Code)
		default:
			return "", fmt.Errorf("calls.start API error %d: %s", out.Error.Code, out.Error.Msg)
		}
	}
	link := strings.TrimSpace(out.Response.JoinLink)
	if link == "" {
		return "", fmt.Errorf("calls.start: empty join_link")
	}
	if i := strings.Index(link, "/call/join/"); i >= 0 {
		link = link[i+len("/call/join/"):]
	}
	if i := strings.IndexAny(link, "?#/"); i >= 0 {
		link = link[:i]
	}
	link = strings.TrimSpace(link)
	if link == "" {
		return "", fmt.Errorf("calls.start: invalid join_link")
	}
	return link, nil
}

func fetchOKSession(
	ctx context.Context,
	client httpDoer,
	profile browserprofile.Profile,
	ep endpoints,
	ua, okAuthToken, deviceID string,
) (string, error) {
	//nolint:gosec // auth_token передаётся в теле POST calls.okcdn.ru по протоколу OK SDK
	sd, err := json.Marshal(okSessionData{
		Version:       3,
		DeviceID:      deviceID,
		ClientVersion: 1.1,
		ClientType:    "SDK_JS",
		AuthToken:     okAuthToken,
	})
	if err != nil {
		return "", err
	}
	form := neturl.Values{
		"session_data":    {string(sd)},
		"method":          {"auth.anonymLogin"},
		"format":          {"JSON"},
		"application_key": {okCallsAppKey},
	}
	var out okLoginResp
	if _, err := postForm(ctx, client, profile, ua, ep.okCalls, form, "", nil, &out); err != nil {
		return "", fmt.Errorf("anonymLogin: %w", err)
	}
	if out.SessionKey == "" {
		return "", fmt.Errorf("%w (code=%d msg=%s)", errOKAuthStale, out.ErrorCode, out.ErrorMsg)
	}
	return out.SessionKey, nil
}

func joinConversation(
	ctx context.Context,
	client httpDoer,
	profile browserprofile.Profile,
	ep endpoints,
	ua, link, okSessionKey string,
	now time.Time,
) (TurnCredentials, error) {
	form := neturl.Values{
		"joinLink":        {link},
		"isVideo":         {"false"},
		"protocolVersion": {"5"},
		"capabilities":    {"2F7F"},
		"method":          {"vchat.joinConversationByLink"},
		"format":          {"JSON"},
		"application_key": {okCallsAppKey},
		"session_key":     {okSessionKey},
	}
	var out okJoinResp
	if _, err := postForm(ctx, client, profile, ua, ep.okCalls, form, "", nil, &out); err != nil {
		return TurnCredentials{}, fmt.Errorf("vchat join: %w", err)
	}
	if out.ErrorCode != 0 {
		if err := classifyOKJoinError(out.ErrorCode, out.ErrorMsg); err != nil {
			return TurnCredentials{}, err
		}
		return TurnCredentials{}, fmt.Errorf("%w (code=%d msg=%s)", errOKSessionStale, out.ErrorCode, out.ErrorMsg)
	}
	if out.TurnServer == nil {
		return TurnCredentials{}, fmt.Errorf("%w (missing turn_server)", errOKSessionStale)
	}
	addrs := parseTURNAddresses(out.TurnServer.URLs)
	if out.TurnServer.Username == "" || out.TurnServer.Credential == "" || len(addrs) == 0 {
		return TurnCredentials{}, fmt.Errorf("vchat join: incomplete turn_server")
	}
	return TurnCredentials{
		Username:    out.TurnServer.Username,
		Password:    out.TurnServer.Credential,
		ServerAddrs: addrs,
		ExpiresAt:   parseTurnExpiry(out.TurnServer.Username, now),
		Link:        link,
	}, nil
}

func isRateLimitText(s string) bool {
	low := strings.ToLower(s)
	return strings.Contains(low, "rate") || strings.Contains(low, "flood") ||
		strings.Contains(low, "too_many") || strings.Contains(low, "too many")
}

func classifyOKJoinError(code int, msg string) error {
	if code == 102 || code == 103 {
		return fmt.Errorf("%w (code=%d)", errOKSessionStale, code)
	}
	low := strings.ToLower(msg)
	switch {
	case strings.Contains(low, "session"):
		return fmt.Errorf("%w (code=%d msg=%s)", errOKSessionStale, code, msg)
	case isRateLimitText(low):
		return fmt.Errorf("%w (code=%d msg=%s)", ErrVKRateLimit, code, msg)
	case strings.Contains(low, "not_found") || strings.Contains(low, "not found") ||
		strings.Contains(low, "not valid") || strings.Contains(low, "invalid"):
		return fmt.Errorf("%w (code=%d msg=%s)", ErrInvalidJoinLink, code, msg)
	case strings.Contains(low, "full") || strings.Contains(low, "limit"):
		return fmt.Errorf("%w (code=%d msg=%s)", ErrCallFull, code, msg)
	default:
		return nil
	}
}

func parseTURNAddresses(rawURLs []string) []string {
	addrs := make([]string, 0, len(rawURLs))
	for _, raw := range rawURLs {
		u := strings.TrimSpace(raw)
		if u == "" {
			continue
		}
		clean, _, _ := strings.Cut(u, "?")
		addr := strings.TrimSpace(strings.TrimPrefix(strings.TrimPrefix(clean, "turn:"), "turns:"))
		if addr != "" {
			addrs = append(addrs, addr)
		}
	}
	return addrs
}

// parseTurnExpiry вычисляет срок годности TURN-кредов из username формата "<expiryUnix>:<userId>".
func parseTurnExpiry(username string, now time.Time) time.Time {
	fallback := now.Add(CredentialLifetime - CacheSafetyMargin).Round(0)
	expStr, _, ok := strings.Cut(username, ":")
	if !ok {
		return fallback
	}
	exp, err := strconv.ParseInt(expStr, 10, 64)
	if err != nil || exp <= 0 {
		return fallback
	}
	ttl := time.Unix(exp, 0).Sub(now) - CacheSafetyMargin
	if ttl < MinCredentialTTL {
		ttl = MinCredentialTTL
	}
	return now.Add(ttl).Round(0)
}
