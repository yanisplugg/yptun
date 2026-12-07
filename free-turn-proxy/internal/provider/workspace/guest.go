package workspace

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"

	"github.com/google/uuid"
	"github.com/samosvalishe/free-turn-proxy/internal/provider"
)

const workspaceAPI = "https://u.myteam.vmailru.net/api/v150/"
const callsAPI = "https://calls.okcdn.ru/fb.do"

type guestReply struct {
	Status  struct{ Code int } `json:"status"`
	Results struct {
		Token     string
		SN        string
		TS        int64
		APIServer string
	}
}
type sessionReply struct {
	Response struct {
		StatusCode int
		Data       struct{ AimSID string }
	}
}
type callsReply struct {
	ErrorCode  int    `json:"error_code"`
	SessionKey string `json:"session_key"`
	TURN       struct {
		Username   string
		Credential string
		URLs       []string
	} `json:"turn_server"`
}

func (p *Provider) startGuestSession(ctx context.Context, device string) (string, error) {
	var guest guestReply
	if err := p.postJSON(ctx, "guest invitation", "rapi/auth/guest", map[string]any{
		"reqId": uuid.NewString(), "params": map[string]any{
			"name": p.guestName, "scopes": []string{"calls/" + p.code},
		},
	}, &guest); err != nil {
		return "", err
	}
	if guest.Status.Code != 20000 || guest.Results.Token == "" || guest.Results.SN == "" || guest.Results.TS <= 0 {
		return "", fmt.Errorf("guest invitation rejected, status %d", guest.Status.Code)
	}

	fields := workspaceClientFields()
	fields.Set("a", guest.Results.Token)
	fields.Set("ts", strconv.FormatInt(guest.Results.TS, 10))
	fields.Set("userSn", guest.Results.SN)
	fields.Set("deviceId", device)
	var session sessionReply
	if err := p.post(ctx, "guest session", workspaceAPI+"wim/aim/startSession", "application/x-www-form-urlencoded", fields.Encode(), &session); err != nil {
		return "", err
	}
	if session.Response.StatusCode != 200 || session.Response.Data.AimSID == "" {
		return "", fmt.Errorf("guest session rejected, status %d", session.Response.StatusCode)
	}
	return session.Response.Data.AimSID, nil
}

func (p *Provider) join(ctx context.Context) (provider.Credentials, error) {
	device := strings.ReplaceAll(uuid.NewString(), "-", "")
	aimSID, err := p.startGuestSession(ctx, device)
	if err != nil {
		return provider.Credentials{}, err
	}

	var grant guestReply
	if grantErr := p.postJSON(ctx, "call grant", "rapi/okcalls/getAuthToken", map[string]any{
		"reqId": uuid.NewString(), "aimsid": aimSID,
	}, &grant); grantErr != nil {
		return provider.Credentials{}, grantErr
	}
	if grant.Status.Code != 20000 || grant.Results.Token == "" {
		return provider.Credentials{}, fmt.Errorf("call grant rejected, status %d", grant.Status.Code)
	}
	api, err := url.Parse(grant.Results.APIServer)
	if err != nil || api.Scheme != "https" || api.Host != "calls.okcdn.ru" || api.User != nil {
		return provider.Credentials{}, errors.New("unexpected call service")
	}
	token := grant.Results.Token
	identity, err := json.Marshal(map[string]any{"auth_token": token, "device_id": device, "version": 3, "client_version": 1.1, "client_type": "SDK_JS"})
	if err != nil {
		return provider.Credentials{}, err
	}
	login, err := p.call(ctx, "call session", "auth.anonymLogin", url.Values{"session_data": {string(identity)}})
	if err != nil {
		return provider.Credentials{}, err
	}
	if login.SessionKey == "" {
		return provider.Credentials{}, errors.New("call service did not issue a session")
	}
	joined, err := p.call(ctx, "join as guest", "vchat.joinConversationByLink", url.Values{
		"joinLink": {p.code}, "session_key": {login.SessionKey}, "anonymToken": {token},
		"isVideo": {"false"}, "protocolVersion": {"6"}, "capabilities": {"253F"},
	})
	if err != nil {
		return provider.Credentials{}, err
	}
	return turnCredentials(joined, p.udp)
}

func turnCredentials(reply callsReply, udp bool) (provider.Credentials, error) {
	transport := "tcp"
	if udp {
		transport = "udp"
	}
	addrs := make([]string, 0, len(reply.TURN.URLs))
	for _, raw := range reply.TURN.URLs {
		u, err := url.Parse(raw)
		if err != nil || u.Scheme != "turn" {
			continue
		}
		if t := u.Query().Get("transport"); t != "" && t != transport {
			continue
		}
		if h, p, e := net.SplitHostPort(u.Opaque); e == nil && h != "" && p != "" {
			addrs = append(addrs, u.Opaque)
		}
	}
	if reply.TURN.Username == "" || reply.TURN.Credential == "" || len(addrs) == 0 {
		return provider.Credentials{}, errors.New("call service did not issue usable TURN credentials")
	}
	return provider.Credentials{User: reply.TURN.Username, Pass: reply.TURN.Credential, ServerAddrs: addrs}, nil
}

func (p *Provider) call(ctx context.Context, label, method string, fields url.Values) (callsReply, error) {
	fields.Set("method", method)
	fields.Set("format", "JSON")
	fields.Set("application_key", callsClientID)
	var result callsReply
	if err := p.post(ctx, label, callsAPI, "application/x-www-form-urlencoded", fields.Encode(), &result); err != nil {
		return result, err
	}
	if result.ErrorCode != 0 {
		return result, fmt.Errorf("%s rejected, status %d", label, result.ErrorCode)
	}
	return result, nil
}

func (p *Provider) postJSON(ctx context.Context, label, path string, request any, response any) error {
	body, err := json.Marshal(request)
	if err != nil {
		return err
	}
	return p.post(ctx, label, workspaceAPI+path, "application/json", string(body), response)
}

func (p *Provider) post(ctx context.Context, label, endpoint, contentType, body string, response any) error {
	for attempt := 0; attempt < 2; attempt++ {
		raw, err := p.exchange(ctx, label, endpoint, contentType, body)
		if err != nil {
			return err
		}
		challenge, err := captchaChallenge(raw)
		if err != nil {
			return err
		}
		if challenge == nil {
			return json.Unmarshal(raw, response)
		}
		if attempt != 0 {
			return errors.New("CAPTCHA confirmation was rejected")
		}
		if p.solver == nil {
			return errors.New("automatic CAPTCHA handler is unavailable")
		}
		token, err := p.solver(ctx, challenge)
		if err != nil {
			return err
		}
		if token == "" {
			return errors.New("CAPTCHA service returned no confirmation")
		}
		body, err = captchaRetryBody(contentType, body, challenge, token)
		if err != nil {
			return err
		}
	}
	return errors.New("CAPTCHA retry exhausted")
}

func captchaChallenge(raw []byte) (map[string]any, error) {
	var value map[string]any
	if err := json.Unmarshal(raw, &value); err != nil {
		return nil, errors.New("invalid service response")
	}
	if nested, ok := value["error"].(map[string]any); ok {
		value = nested
	}
	if code, _ := value["error_code"].(float64); code == 14 {
		return value, nil
	}
	return nil, nil
}

func captchaRetryBody(contentType, body string, challenge map[string]any, token string) (string, error) {
	fields := map[string]string{"success_token": token}
	for _, name := range []string{"captcha_sid", "captcha_ts", "captcha_attempt"} {
		if value, ok := challenge[name]; ok {
			switch value := value.(type) {
			case string:
				fields[name] = value
			case float64:
				fields[name] = strconv.FormatFloat(value, 'f', -1, 64)
			}
		}
	}
	if fields["captcha_sid"] != "" {
		fields["captcha_key"] = ""
		fields["is_sound_captcha"] = "0"
		if fields["captcha_attempt"] == "" || fields["captcha_attempt"] == "0" {
			fields["captcha_attempt"] = "1"
		}
	}
	if contentType == "application/json" {
		var original map[string]json.RawMessage
		if err := json.Unmarshal([]byte(body), &original); err != nil {
			return "", err
		}
		for key, value := range fields {
			original[key], _ = json.Marshal(value)
		}
		data, err := json.Marshal(original)
		return string(data), err
	}
	original, err := url.ParseQuery(body)
	if err != nil {
		return "", err
	}
	for key, value := range fields {
		original.Set(key, value)
	}
	return original.Encode(), nil
}

func (p *Provider) exchange(ctx context.Context, label, endpoint, contentType, body string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, strings.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", contentType)
	res, err := p.client.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, fmt.Errorf("%s: network request failed: %w", label, errTemporaryRequest)
	}
	defer func() { _ = res.Body.Close() }()
	if res.StatusCode != http.StatusOK {
		if res.StatusCode == http.StatusRequestTimeout ||
			(res.StatusCode >= 500 && res.StatusCode <= 599) {
			return nil, fmt.Errorf("%s: HTTP %d: %w", label, res.StatusCode, errTemporaryRequest)
		}
		return nil, fmt.Errorf("%s: HTTP %d", label, res.StatusCode)
	}
	raw, err := io.ReadAll(io.LimitReader(res.Body, (512<<10)+1))
	if err != nil {
		return nil, fmt.Errorf("%s: response read failed: %w", label, errTemporaryRequest)
	}
	if len(raw) > 512<<10 {
		return nil, fmt.Errorf("%s: invalid response", label)
	}
	return raw, nil
}
