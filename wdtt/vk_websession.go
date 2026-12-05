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

var (
	vkSessionMu        sync.RWMutex
	vkSessionCookies   string
	vkSessionUserAgent string
	vkSessionDeviceID  = uuid.NewString()
	vkWebFetchMu       sync.Mutex
)

// SetVkSession stores logged-in VK web-session cookies and optional User-Agent for account mode.
func SetVkSession(cookies, userAgent string) {
	vkSessionMu.Lock()
	vkSessionCookies = strings.TrimSpace(cookies)
	vkSessionUserAgent = strings.TrimSpace(userAgent)
	vkSessionMu.Unlock()
}

func getVkSession() (string, string) {
	vkSessionMu.RLock()
	defer vkSessionMu.RUnlock()
	return vkSessionCookies, vkSessionUserAgent
}

func normalizeWebJoinLink(raw string) string {
	s := strings.TrimSpace(raw)
	if idx := strings.LastIndex(s, "/"); idx >= 0 {
		s = s[idx+1:]
	}
	if q := strings.IndexByte(s, '?'); q >= 0 {
		s = s[:q]
	}
	return strings.TrimSpace(s)
}

func fetchTurnCredsByWebSession(ctx context.Context, link, cookies, ua string, streamID int) (string, string, []string, error) {
	link = normalizeWebJoinLink(link)
	vkWebFetchMu.Lock()
	defer vkWebFetchMu.Unlock()

	if u, p, urls, ok := getInjectedTurnCreds(link); ok {
		return u, p, urls, nil
	}

	client, err := tlsclient.NewHttpClient(tlsclient.NewNoopLogger(),
		tlsclient.WithClientProfile(profiles.Chrome_133),
		tlsclient.WithRandomTLSExtensionOrder(),
		tlsclient.WithTimeoutSeconds(20),
	)
	if err != nil {
		return "", "", nil, fmt.Errorf("wdtt web session tls client: %w", err)
	}

	postForm := func(rawURL string, form neturl.Values, cookieHdr string, dst any) error {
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
		if cookieHdr != "" {
			req.Header.Set("Cookie", cookieHdr)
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

	var webTok struct {
		Type string `json:"type"`
		Data struct {
			AccessToken string `json:"access_token"`
		} `json:"data"`
		ErrorInfo string `json:"error_info"`
	}
	if err := postForm("https://login.vk.ru/?act=web_token", neturl.Values{"version": {"1"}, "app_id": {"6287487"}}, cookies, &webTok); err != nil {
		return "", "", nil, fmt.Errorf("vk web_token: %w", err)
	}
	if webTok.Type != "okay" || webTok.Data.AccessToken == "" {
		return "", "", nil, fmt.Errorf("vk session expired or invalid (type=%q info=%q)", webTok.Type, webTok.ErrorInfo)
	}

	var execResp struct {
		Response struct {
			Token string `json:"token"`
		} `json:"response"`
		Error *struct {
			Code int    `json:"error_code"`
			Msg  string `json:"error_msg"`
		} `json:"error"`
	}
	if err := postForm("https://api.vk.ru/method/execute?v=5.282&client_id=6287487", neturl.Values{
		"code":         {`return API.messages.getCallToken({"env":"production"});`},
		"access_token": {webTok.Data.AccessToken},
	}, "", &execResp); err != nil {
		return "", "", nil, fmt.Errorf("vk getCallToken: %w", err)
	}
	if execResp.Error != nil {
		return "", "", nil, fmt.Errorf("vk getCallToken error %d: %s", execResp.Error.Code, execResp.Error.Msg)
	}
	if execResp.Response.Token == "" {
		return "", "", nil, fmt.Errorf("vk getCallToken: empty token")
	}

	sd, _ := json.Marshal(struct {
		Version       int     `json:"version"`
		DeviceID      string  `json:"device_id"`
		ClientVersion float64 `json:"client_version"`
		ClientType    string  `json:"client_type"`
		AuthToken     string  `json:"auth_token"`
	}{
		Version:       3,
		DeviceID:      vkSessionDeviceID,
		ClientVersion: 1.1,
		ClientType:    "SDK_JS",
		AuthToken:     execResp.Response.Token,
	})
	var okLogin struct {
		SessionKey string `json:"session_key"`
		ErrorCode  int    `json:"error_code"`
		ErrorMsg   string `json:"error_msg"`
	}
	if err := postForm("https://calls.okcdn.ru/fb.do", neturl.Values{
		"session_data":    {string(sd)},
		"method":          {"auth.anonymLogin"},
		"format":          {"JSON"},
		"application_key": {"CGMMEJLGDIHBABABA"},
	}, "", &okLogin); err != nil {
		return "", "", nil, fmt.Errorf("vk ok anonymLogin: %w", err)
	}
	if okLogin.SessionKey == "" {
		return "", "", nil, fmt.Errorf("vk ok anonymLogin error %d: %s", okLogin.ErrorCode, okLogin.ErrorMsg)
	}

	var okJoin struct {
		TurnServer *struct {
			Username   string   `json:"username"`
			Credential string   `json:"credential"`
			URLs       []string `json:"urls"`
		} `json:"turn_server"`
		ErrorCode int    `json:"error_code"`
		ErrorMsg  string `json:"error_msg"`
	}
	if err := postForm("https://calls.okcdn.ru/fb.do", neturl.Values{
		"joinLink":        {link},
		"isVideo":         {"false"},
		"protocolVersion": {"5"},
		"capabilities":    {"2F7F"},
		"method":          {"vchat.joinConversationByLink"},
		"format":          {"JSON"},
		"application_key": {"CGMMEJLGDIHBABABA"},
		"session_key":     {okLogin.SessionKey},
	}, "", &okJoin); err != nil {
		return "", "", nil, fmt.Errorf("vk vchat join: %w", err)
	}
	if okJoin.ErrorCode != 0 {
		return "", "", nil, fmt.Errorf("vk vchat join error %d: %s", okJoin.ErrorCode, okJoin.ErrorMsg)
	}
	if okJoin.TurnServer == nil || okJoin.TurnServer.Username == "" || okJoin.TurnServer.Credential == "" {
		return "", "", nil, fmt.Errorf("vk vchat join: missing turn_server")
	}
	addrs := turnURLsToAddresses(okJoin.TurnServer.URLs)
	if len(addrs) == 0 {
		return "", "", nil, fmt.Errorf("vk vchat join: no turn urls")
	}
	log.Printf("[STREAM %d] [VK Auth] Account web-session TURN creds acquired (urls=%d)", streamID, len(addrs))
	injectTurnCreds(link, okJoin.TurnServer.Username, okJoin.TurnServer.Credential, okJoin.TurnServer.URLs)
	return okJoin.TurnServer.Username, okJoin.TurnServer.Credential, addrs, nil
}
