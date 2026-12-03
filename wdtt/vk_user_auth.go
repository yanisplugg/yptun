package wdtt

import (
	"bytes"
	"context"
	"crypto/md5"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	neturl "net/url"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	fhttp "github.com/bogdanfinn/fhttp"
	tlsclient "github.com/bogdanfinn/tls-client"
	"github.com/bogdanfinn/tls-client/profiles"
	"github.com/google/uuid"
)

var (
	vkUserAuthInputValue atomic.Value

	vkWebTokenMu        sync.Mutex
	vkWebTokenCookieKey string
	vkWebTokenCached    string
	vkWebTokenExpiresAt time.Time
)

func init() {
	vkUserAuthInputValue.Store("")
}

// setVkUserAuthInput stores the user-provided VK session credential (access_token, OAuth redirect URL,
// or Cookie header containing remixsid). Empty string disables user-token auth (anonymous mode).
func setVkUserAuthInput(raw string) string {
	trimmed := strings.TrimSpace(raw)
	vkUserAuthInputValue.Store(trimmed)
	if trimmed == "" {
		vkWebTokenMu.Lock()
		vkWebTokenCookieKey = ""
		vkWebTokenCached = ""
		vkWebTokenExpiresAt = time.Time{}
		vkWebTokenMu.Unlock()
	}
	return trimmed
}

func getVkUserAuthInput() string {
	v, _ := vkUserAuthInputValue.Load().(string)
	return strings.TrimSpace(v)
}

// parseVkUserAuthInput detects whether raw is an OAuth URL/fragment, a Cookie header / cookies.txt,
// or a direct VK access_token.
func parseVkUserAuthInput(raw string) (accessToken string, cookieHeader string) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return "", ""
	}

	// 1. OAuth redirect URL or query/fragment containing access_token=...
	if idx := strings.Index(trimmed, "access_token="); idx >= 0 {
		rest := trimmed[idx+len("access_token="):]
		if amp := strings.IndexAny(rest, "& \r\n\t#"); amp >= 0 {
			rest = rest[:amp]
		}
		if decoded, err := neturl.QueryUnescape(rest); err == nil && strings.TrimSpace(decoded) != "" {
			return strings.TrimSpace(decoded), ""
		}
		if strings.TrimSpace(rest) != "" {
			return strings.TrimSpace(rest), ""
		}
	}

	// 2. Netscape cookies.txt or Cookie header (e.g. "remixsid=...; ...")
	if strings.Contains(trimmed, "remixsid=") || strings.Contains(trimmed, "\t") || strings.Contains(trimmed, ";") {
		if normalized := normalizeVkCookieHeader(trimmed); normalized != "" {
			return "", normalized
		}
	}

	// 3. Raw access_token (single line)
	firstLine := strings.TrimSpace(strings.Split(trimmed, "\n")[0])
	return firstLine, ""
}

func normalizeVkCookieHeader(raw string) string {
	var pairs []string
	for _, line := range strings.Split(raw, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		if strings.Contains(line, "\t") {
			cols := strings.Split(line, "\t")
			if len(cols) >= 7 {
				name := strings.TrimSpace(cols[5])
				val := strings.TrimSpace(cols[6])
				if name != "" {
					pairs = append(pairs, name+"="+val)
				}
			}
			continue
		}
		// Strip optional "Cookie:" prefix
		if strings.HasPrefix(strings.ToLower(line), "cookie:") {
			line = strings.TrimSpace(line[len("cookie:"):])
		}
		for _, part := range strings.Split(line, ";") {
			part = strings.TrimSpace(part)
			if strings.Contains(part, "=") {
				pairs = append(pairs, part)
			}
		}
	}
	return strings.Join(pairs, "; ")
}

func resolveVkUserAccessToken(ctx context.Context, client tlsclient.HttpClient, profile Profile, rawInput string) (string, error) {
	accessToken, cookieHeader := parseVkUserAuthInput(rawInput)
	if accessToken != "" {
		return accessToken, nil
	}
	if cookieHeader == "" {
		return "", fmt.Errorf("empty VK user auth input")
	}

	vkWebTokenMu.Lock()
	if vkWebTokenCookieKey == cookieHeader && vkWebTokenCached != "" && time.Now().Before(vkWebTokenExpiresAt) {
		tok := vkWebTokenCached
		vkWebTokenMu.Unlock()
		return tok, nil
	}
	vkWebTokenMu.Unlock()

	endpoints := []struct {
		url    string
		origin string
	}{
		{"https://login.vk.com/?act=web_token&version=1&app_id=6287487", "https://vk.com"},
		{"https://login.vk.ru/?act=web_token&version=1&app_id=6287487", "https://vk.ru"},
	}

	var lastErr error
	for _, ep := range endpoints {
		req, err := fhttp.NewRequestWithContext(ctx, "POST", ep.url, bytes.NewBufferString("version=1&app_id=6287487"))
		if err != nil {
			lastErr = err
			continue
		}
		req.Header.Set("User-Agent", profile.UserAgent)
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		req.Header.Set("Cookie", cookieHeader)
		req.Header.Set("Origin", ep.origin)
		req.Header.Set("Referer", ep.origin+"/")
		req.Header.Set("Accept", "application/json, text/plain, */*")

		resp, err := client.Do(req)
		if err != nil {
			lastErr = err
			continue
		}
		body, readErr := io.ReadAll(resp.Body)
		resp.Body.Close()
		if readErr != nil {
			lastErr = readErr
			continue
		}

		var parsed struct {
			Type string `json:"type"`
			Data struct {
				AccessToken string `json:"access_token"`
				Expires     int64  `json:"expires"`
			} `json:"data"`
			ErrorInfo string `json:"error_info"`
		}
		if err := json.Unmarshal(body, &parsed); err != nil {
			lastErr = fmt.Errorf("web_token decode: %w", err)
			continue
		}
		if parsed.Data.AccessToken != "" {
			expiresAt := time.Now().Add(25 * time.Minute)
			if parsed.Data.Expires > 0 {
				exp := time.Unix(parsed.Data.Expires, 0).Add(-60 * time.Second)
				if exp.After(time.Now().Add(time.Minute)) {
					expiresAt = exp
				}
			}
			vkWebTokenMu.Lock()
			vkWebTokenCookieKey = cookieHeader
			vkWebTokenCached = parsed.Data.AccessToken
			vkWebTokenExpiresAt = expiresAt
			vkWebTokenMu.Unlock()
			return parsed.Data.AccessToken, nil
		}
		lastErr = fmt.Errorf("web_token rejected (type=%q, info=%q)", parsed.Type, parsed.ErrorInfo)
	}
	return "", fmt.Errorf("VK cookie exchange failed (check remixsid): %w", lastErr)
}

func signOkApiParams(params map[string]string, sessionSecretKey string) string {
	keys := make([]string, 0, len(params))
	for k := range params {
		if k == "sig" || k == "session_key" || k == "access_token" {
			continue
		}
		keys = append(keys, k)
	}
	sort.Strings(keys)
	var b strings.Builder
	for _, k := range keys {
		b.WriteString(k)
		b.WriteByte('=')
		b.WriteString(params[k])
	}
	b.WriteString(sessionSecretKey)
	sum := md5.Sum([]byte(b.String()))
	return hex.EncodeToString(sum[:])
}

func fetchUserTokenVkCreds(ctx context.Context, link string, streamID int, rawInput string) (string, string, []string, error) {
	profile := getRandomProfile()
	jar := tlsclient.NewCookieJar()
	client, err := tlsclient.NewHttpClient(tlsclient.NewNoopLogger(),
		tlsclient.WithTimeoutSeconds(20),
		tlsclient.WithClientProfile(profiles.Chrome_146),
		tlsclient.WithCookieJar(jar),
	)
	if err != nil {
		return "", "", nil, fmt.Errorf("failed to init tls_client for user auth: %w", err)
	}

	userToken, err := resolveVkUserAccessToken(ctx, client, profile, rawInput)
	if err != nil {
		return "", "", nil, err
	}

	doPost := func(targetURL string, form neturl.Values, origin string) (map[string]interface{}, error) {
		req, err := fhttp.NewRequestWithContext(ctx, "POST", targetURL, bytes.NewBufferString(form.Encode()))
		if err != nil {
			return nil, err
		}
		req.Header.Set("User-Agent", profile.UserAgent)
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		req.Header.Set("Origin", origin)
		req.Header.Set("Referer", origin+"/")
		resp, err := client.Do(req)
		if err != nil {
			return nil, err
		}
		defer resp.Body.Close()
		body, err := io.ReadAll(resp.Body)
		if err != nil {
			return nil, err
		}
		var out map[string]interface{}
		if err := json.Unmarshal(body, &out); err != nil {
			return nil, fmt.Errorf("json decode (%s): %w", targetURL, err)
		}
		return out, nil
	}

	// Path A: authenticated messages.getCallToken -> OK auth.loginByToken -> vchat.joinConversationByLink
	user, pass, addrs, pathAErr := fetchUserTokenViaCallToken(doPost, link, streamID, userToken)
	if pathAErr == nil {
		log.Printf("[STREAM %d] [VK UserAuth] Success via messages.getCallToken (urls=%d)", streamID, len(addrs))
		return user, pass, addrs, nil
	}
	if callErr, ok := asCallUnavailableError(pathAErr); ok {
		return "", "", nil, callErr
	}
	log.Printf("[STREAM %d] [VK UserAuth] messages.getCallToken path failed (%v), trying calls.getAnonymousToken with user token", streamID, pathAErr)

	// Path B: fallback — calls.getAnonymousToken using the authenticated user's access_token
	user, pass, addrs, pathBErr := fetchUserTokenViaCallsAnonToken(doPost, link, streamID, userToken)
	if pathBErr == nil {
		log.Printf("[STREAM %d] [VK UserAuth] Success via user access_token fallback (urls=%d)", streamID, len(addrs))
		return user, pass, addrs, nil
	}
	return "", "", nil, fmt.Errorf("VK user auth failed (primary: %v; fallback: %v)", pathAErr, pathBErr)
}

func fetchUserTokenViaCallToken(
	doPost func(string, neturl.Values, string) (map[string]interface{}, error),
	link string,
	streamID int,
	userToken string,
) (string, string, []string, error) {
	// Step 1: messages.getCallToken
	form1 := neturl.Values{}
	form1.Set("access_token", userToken)
	form1.Set("v", "5.275")
	resp1, err := doPost("https://api.vk.ru/method/messages.getCallToken", form1, "https://vk.ru")
	if err != nil {
		return "", "", nil, err
	}
	if errObj, hasErr := resp1["error"].(map[string]interface{}); hasErr {
		if callErr := fatalCallError(resp1); callErr != nil {
			return "", "", nil, callErr
		}
		return "", "", nil, fmt.Errorf("messages.getCallToken error: %v", errObj)
	}
	respMap, ok := resp1["response"].(map[string]interface{})
	if !ok {
		return "", "", nil, fmt.Errorf("messages.getCallToken: missing response")
	}
	okToken, _ := respMap["token"].(string)
	if okToken == "" {
		return "", "", nil, fmt.Errorf("messages.getCallToken: empty token")
	}
	apiEndpoint, _ := respMap["api_endpoint"].(string)
	if apiEndpoint == "" {
		apiEndpoint = "https://calls.okcdn.ru"
	}
	apiEndpoint = strings.TrimRight(apiEndpoint, "/")

	// Step 2: OK auth.loginByToken
	sessionData := fmt.Sprintf(`{"version":2,"device_id":"%s","client_version":1.1,"client_type":"SDK_JS"}`, uuid.New())
	form2 := neturl.Values{}
	form2.Set("method", "auth.loginByToken")
	form2.Set("token", okToken)
	form2.Set("session_data", sessionData)
	form2.Set("format", "JSON")
	form2.Set("application_key", "CGMMEJLGDIHBABABA")
	resp2, err := doPost(apiEndpoint+"/fb.do", form2, "https://vk.ru")
	if err != nil {
		return "", "", nil, err
	}
	sessionKey, _ := resp2["session_key"].(string)
	if sessionKey == "" {
		return "", "", nil, fmt.Errorf("auth.loginByToken: missing session_key (%v)", resp2)
	}
	sessionSecret, _ := resp2["session_secret_key"].(string)

	// Step 3: vchat.joinConversationByLink (signed if session_secret_key is returned)
	params := map[string]string{
		"application_key": "CGMMEJLGDIHBABABA",
		"capabilities":    "2F7F",
		"format":          "JSON",
		"isVideo":         "false",
		"joinLink":        link,
		"method":          "vchat.joinConversationByLink",
		"protocolVersion": "5",
	}
	form3 := neturl.Values{}
	for k, v := range params {
		form3.Set(k, v)
	}
	if sessionSecret != "" {
		form3.Set("sig", signOkApiParams(params, sessionSecret))
	}
	form3.Set("session_key", sessionKey)

	resp3, err := doPost(apiEndpoint+"/fb.do", form3, "https://vk.ru")
	if err != nil {
		return "", "", nil, err
	}
	return parseTurnServerFromOkResponse(resp3, streamID)
}

func fetchUserTokenViaCallsAnonToken(
	doPost func(string, neturl.Values, string) (map[string]interface{}, error),
	link string,
	streamID int,
	userToken string,
) (string, string, []string, error) {
	form1 := neturl.Values{}
	form1.Set("vk_join_link", "https://vk.com/call/join/"+link)
	form1.Set("name", generateName())
	form1.Set("access_token", userToken)
	form1.Set("v", "5.275")
	resp1, err := doPost("https://api.vk.ru/method/calls.getAnonymousToken?v=5.275&client_id=6287487", form1, "https://vk.ru")
	if err != nil {
		return "", "", nil, err
	}
	if errObj, hasErr := resp1["error"].(map[string]interface{}); hasErr {
		if callErr := fatalCallError(resp1); callErr != nil {
			return "", "", nil, callErr
		}
		return "", "", nil, fmt.Errorf("calls.getAnonymousToken error: %v", errObj)
	}
	respMap, ok := resp1["response"].(map[string]interface{})
	if !ok {
		return "", "", nil, fmt.Errorf("calls.getAnonymousToken: missing response")
	}
	token2, _ := respMap["token"].(string)
	if token2 == "" {
		return "", "", nil, fmt.Errorf("calls.getAnonymousToken: empty token")
	}

	sessionData := fmt.Sprintf(`{"version":2,"device_id":"%s","client_version":1.1,"client_type":"SDK_JS"}`, uuid.New())
	form2 := neturl.Values{}
	form2.Set("session_data", sessionData)
	form2.Set("method", "auth.anonymLogin")
	form2.Set("format", "JSON")
	form2.Set("application_key", "CGMMEJLGDIHBABABA")
	resp2, err := doPost("https://calls.okcdn.ru/fb.do", form2, "https://vk.ru")
	if err != nil {
		return "", "", nil, err
	}
	sessionKey, _ := resp2["session_key"].(string)
	if sessionKey == "" {
		return "", "", nil, fmt.Errorf("auth.anonymLogin: missing session_key")
	}

	form3 := neturl.Values{}
	form3.Set("joinLink", link)
	form3.Set("isVideo", "false")
	form3.Set("protocolVersion", "5")
	form3.Set("capabilities", "2F7F")
	form3.Set("anonymToken", token2)
	form3.Set("method", "vchat.joinConversationByLink")
	form3.Set("format", "JSON")
	form3.Set("application_key", "CGMMEJLGDIHBABABA")
	form3.Set("session_key", sessionKey)
	resp3, err := doPost("https://calls.okcdn.ru/fb.do", form3, "https://vk.ru")
	if err != nil {
		return "", "", nil, err
	}
	return parseTurnServerFromOkResponse(resp3, streamID)
}

func parseTurnServerFromOkResponse(resp map[string]interface{}, streamID int) (string, string, []string, error) {
	tsRaw, ok := resp["turn_server"].(map[string]interface{})
	if !ok {
		return "", "", nil, fmt.Errorf("missing turn_server in response: %v", resp)
	}
	user, _ := tsRaw["username"].(string)
	pass, _ := tsRaw["credential"].(string)
	urlsRaw, _ := tsRaw["urls"].([]interface{})
	if user == "" || pass == "" || len(urlsRaw) == 0 {
		return "", "", nil, fmt.Errorf("incomplete turn_server in response")
	}
	var addresses []string
	for _, u := range urlsRaw {
		if urlStr, ok := u.(string); ok {
			addresses = append(addresses, turnURLsToAddresses([]string{urlStr})...)
		}
	}
	if len(addresses) == 0 {
		return "", "", nil, fmt.Errorf("no valid TURN addresses found")
	}
	log.Printf("[STREAM %d] [VK UserAuth] TURN urls (%d total)", streamID, len(addresses))
	return user, pass, addresses, nil
}
