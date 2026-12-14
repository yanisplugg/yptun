package wdtt

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	neturl "net/url"
	"strings"
	"sync"

	fhttp "github.com/bogdanfinn/fhttp"
	tlsclient "github.com/bogdanfinn/tls-client"
	"github.com/bogdanfinn/tls-client/profiles"
	"github.com/google/uuid"
)

const (
	accountAutoCallPlaceholder = "auto"

	vkAccountWebTokenURL   = "https://login.vk.ru/?act=web_token"
	vkAccountExecuteURL    = "https://api.vk.ru/method/execute?v=5.282&client_id=6287487"
	vkAccountCallsStartURL = "https://api.vk.ru/method/calls.start?v=5.199"
	vkAccountOKCallsURL    = "https://calls.okcdn.ru/fb.do"
	vkAccountWebTokenAppID = "6287487"
	vkAccountOKAppKey      = "CGMMEJLGDIHBABABA"
)

type vkAccountEndpoints struct {
	webToken   string
	execute    string
	callsStart string
	okCalls    string
}

var (
	vkAccountMu           sync.Mutex
	vkAccountCookies      string
	vkAccountUA           string
	vkAccountWebToken     string
	vkAccountOKAuthToken  string
	vkAccountOKSessionKey string
	vkAccountOKDeviceID   string
	vkAccountAutoCallLink string
	vkAccountEp           = vkAccountEndpoints{
		webToken:   vkAccountWebTokenURL,
		execute:    vkAccountExecuteURL,
		callsStart: vkAccountCallsStartURL,
		okCalls:    vkAccountOKCallsURL,
	}
	vkAccountNewClient = defaultVkAccountClient
)

func defaultVkAccountClient() (tlsclient.HttpClient, error) {
	return tlsclient.NewHttpClient(
		tlsclient.NewNoopLogger(),
		tlsclient.WithClientProfile(profiles.Chrome_131),
		tlsclient.WithTimeoutSeconds(20),
		tlsclient.WithNotFollowRedirects(),
	)
}

func setVkAccountSession(cookies, ua string) {
	vkAccountMu.Lock()
	defer vkAccountMu.Unlock()
	cookies = strings.TrimSpace(cookies)
	ua = strings.TrimSpace(ua)
	if cookies != vkAccountCookies || ua != vkAccountUA {
		vkAccountCookies = cookies
		vkAccountUA = ua
		vkAccountWebToken = ""
		vkAccountOKAuthToken = ""
		vkAccountOKSessionKey = ""
		vkAccountAutoCallLink = ""
	}
}

func hasVkAccountSession() bool {
	vkAccountMu.Lock()
	defer vkAccountMu.Unlock()
	return vkAccountCookies != ""
}

func fetchAccountVkSessionCreds(ctx context.Context, link string, streamID int) (string, string, []string, error) {
	vkAccountMu.Lock()
	defer vkAccountMu.Unlock()

	if u, p, urls, ok := getInjectedTurnCreds(link); ok {
		return u, p, urls, nil
	}
	if vkAccountCookies == "" {
		return "", "", nil, fmt.Errorf("VK account session cookies are empty")
	}

	client, err := vkAccountNewClient()
	if err != nil {
		return "", "", nil, fmt.Errorf("vk account tls client: %w", err)
	}
	ua := vkAccountUA
	if ua == "" {
		ua = vkCallsProfile.UserAgent
	}

	if vkAccountWebToken == "" {
		tok, err := vkAccountMintWebToken(ctx, client, vkAccountEp.webToken, vkAccountCookies, ua)
		if err != nil {
			return "", "", nil, err
		}
		vkAccountWebToken = tok
	}

	targetLink := normalizeAccountJoinLink(link)
	autoCreated := targetLink == "" || strings.EqualFold(targetLink, accountAutoCallPlaceholder)
	if autoCreated {
		if vkAccountAutoCallLink == "" {
			created, err := vkAccountCreateCall(ctx, client, vkAccountEp.callsStart, vkAccountWebToken, ua)
			if err != nil {
				if isVkAccountTokenStale(err) {
					vkAccountWebToken, vkAccountOKAuthToken, vkAccountOKSessionKey = "", "", ""
				}
				return "", "", nil, err
			}
			vkAccountAutoCallLink = created
			log.Printf("[STREAM %d] [VK Auth] Создан звонок VK для аккаунта", streamID)
		}
		targetLink = vkAccountAutoCallLink
	}

	if vkAccountOKAuthToken == "" {
		okTok, err := vkAccountFetchCallToken(ctx, client, vkAccountEp.execute, vkAccountWebToken, ua)
		if err != nil {
			if isVkAccountTokenStale(err) {
				vkAccountWebToken, vkAccountOKAuthToken, vkAccountOKSessionKey = "", "", ""
			}
			return "", "", nil, err
		}
		vkAccountOKAuthToken = okTok
	}

	if vkAccountOKSessionKey == "" {
		if vkAccountOKDeviceID == "" {
			vkAccountOKDeviceID = uuid.NewString()
		}
		sk, err := vkAccountFetchOKSession(ctx, client, vkAccountEp.okCalls, vkAccountOKAuthToken, vkAccountOKDeviceID, ua)
		if err != nil {
			vkAccountOKAuthToken, vkAccountOKSessionKey = "", ""
			return "", "", nil, err
		}
		vkAccountOKSessionKey = sk
	}

	u, p, urls, err := vkAccountJoinConversation(ctx, client, vkAccountEp.okCalls, targetLink, vkAccountOKSessionKey, ua)
	if err != nil {
		vkAccountOKSessionKey = ""
		if autoCreated {
			vkAccountAutoCallLink = ""
		}
		return "", "", nil, err
	}

	injectTurnCreds(link, u, p, urls)
	addrs := turnURLsToAddresses(urls)
	log.Printf("[STREAM %d] [VK Auth] TURN-креды аккаунта: TURN %s", streamID, strings.Join(addrs, ", "))
	return u, p, addrs, nil
}

func normalizeAccountJoinLink(s string) string {
	s = strings.TrimSpace(s)
	if i := strings.Index(s, "/call/join/"); i >= 0 {
		s = s[i+len("/call/join/"):]
	}
	if i := strings.IndexAny(s, "?#/"); i >= 0 {
		s = s[:i]
	}
	return strings.TrimSpace(s)
}

func isVkAccountTokenStale(err error) bool {
	if err == nil {
		return false
	}
	msg := err.Error()
	return strings.Contains(msg, "code=5") || strings.Contains(msg, "code=1116")
}

func vkAccountPostForm(ctx context.Context, client tlsclient.HttpClient, rawURL string, form neturl.Values, cookies, ua string, dst any) error {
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
	req.Header.Set("User-Agent", ua)
	if cookies != "" {
		req.Header.Set("Cookie", cookies)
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

func vkAccountMintWebToken(ctx context.Context, client tlsclient.HttpClient, endpoint, cookies, ua string) (string, error) {
	var out struct {
		Type string `json:"type"`
		Data struct {
			AccessToken string `json:"access_token"`
		} `json:"data"`
		ErrorInfo string `json:"error_info"`
	}
	err := vkAccountPostForm(ctx, client, endpoint, neturl.Values{
		"version": {"1"},
		"app_id":  {vkAccountWebTokenAppID},
	}, cookies, ua, &out)
	if err != nil {
		return "", fmt.Errorf("vk web_token: %w", err)
	}
	if out.Type != "okay" || out.Data.AccessToken == "" {
		return "", fmt.Errorf("vk web_token failed (type=%q info=%q)", out.Type, out.ErrorInfo)
	}
	return out.Data.AccessToken, nil
}

func vkAccountCreateCall(ctx context.Context, client tlsclient.HttpClient, endpoint, webToken, ua string) (string, error) {
	var out struct {
		Response struct {
			JoinLink string `json:"join_link"`
		} `json:"response"`
		Error *struct {
			Code int    `json:"error_code"`
			Msg  string `json:"error_msg"`
		} `json:"error"`
	}
	err := vkAccountPostForm(ctx, client, endpoint, neturl.Values{
		"access_token": {webToken},
	}, "", ua, &out)
	if err != nil {
		return "", fmt.Errorf("vk calls.start: %w", err)
	}
	if out.Error != nil {
		return "", fmt.Errorf("vk calls.start error code=%d: %s", out.Error.Code, out.Error.Msg)
	}
	code := normalizeAccountJoinLink(out.Response.JoinLink)
	if code == "" {
		return "", fmt.Errorf("vk calls.start: empty join_link")
	}
	return code, nil
}

func vkAccountFetchCallToken(ctx context.Context, client tlsclient.HttpClient, endpoint, webToken, ua string) (string, error) {
	var out struct {
		Response struct {
			Token string `json:"token"`
		} `json:"response"`
		Error *struct {
			Code int    `json:"error_code"`
			Msg  string `json:"error_msg"`
		} `json:"error"`
	}
	err := vkAccountPostForm(ctx, client, endpoint, neturl.Values{
		"code":         {`return API.messages.getCallToken({"env":"production"});`},
		"access_token": {webToken},
	}, "", ua, &out)
	if err != nil {
		return "", fmt.Errorf("vk getCallToken: %w", err)
	}
	if out.Error != nil {
		return "", fmt.Errorf("vk getCallToken error code=%d: %s", out.Error.Code, out.Error.Msg)
	}
	if out.Response.Token == "" {
		return "", fmt.Errorf("vk getCallToken: empty token")
	}
	return out.Response.Token, nil
}

func vkAccountFetchOKSession(ctx context.Context, client tlsclient.HttpClient, endpoint, okAuthToken, deviceID, ua string) (string, error) {
	sd, err := json.Marshal(struct {
		Version       int     `json:"version"`
		DeviceID      string  `json:"device_id"`
		ClientVersion float64 `json:"client_version"`
		ClientType    string  `json:"client_type"`
		AuthToken     string  `json:"auth_token"`
	}{
		Version:       3,
		DeviceID:      deviceID,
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
	err = vkAccountPostForm(ctx, client, endpoint, neturl.Values{
		"session_data":    {string(sd)},
		"method":          {"auth.anonymLogin"},
		"format":          {"JSON"},
		"application_key": {vkAccountOKAppKey},
	}, "", ua, &out)
	if err != nil {
		return "", fmt.Errorf("ok anonymLogin: %w", err)
	}
	if out.SessionKey == "" {
		return "", fmt.Errorf("ok anonymLogin failed (code=%d msg=%s)", out.ErrorCode, out.ErrorMsg)
	}
	return out.SessionKey, nil
}

func vkAccountJoinConversation(ctx context.Context, client tlsclient.HttpClient, endpoint, link, okSessionKey, ua string) (string, string, []string, error) {
	var out struct {
		TurnServer *struct {
			Username   string   `json:"username"`
			Credential string   `json:"credential"`
			URLs       []string `json:"urls"`
		} `json:"turn_server"`
		ErrorCode int    `json:"error_code"`
		ErrorMsg  string `json:"error_msg"`
	}
	err := vkAccountPostForm(ctx, client, endpoint, neturl.Values{
		"joinLink":        {link},
		"isVideo":         {"false"},
		"protocolVersion": {"5"},
		"session_key":     {okSessionKey},
		"method":          {"vchat.joinConversationByLink"},
		"format":          {"JSON"},
		"application_key": {vkAccountOKAppKey},
	}, "", ua, &out)
	if err != nil {
		return "", "", nil, fmt.Errorf("ok joinConversation: %w", err)
	}
	if out.TurnServer == nil || out.TurnServer.Username == "" || out.TurnServer.Credential == "" || len(out.TurnServer.URLs) == 0 {
		return "", "", nil, fmt.Errorf("ok joinConversation failed (code=%d msg=%s)", out.ErrorCode, out.ErrorMsg)
	}
	return out.TurnServer.Username, out.TurnServer.Credential, out.TurnServer.URLs, nil
}
