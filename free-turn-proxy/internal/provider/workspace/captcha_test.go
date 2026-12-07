package workspace

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"testing"
)

type challengeTransport func(*http.Request) (*http.Response, error)

func (fn challengeTransport) RoundTrip(r *http.Request) (*http.Response, error) { return fn(r) }

func TestGuestCaptchaResumesSameOperation(t *testing.T) {
	p, err := New("https://calls.myteam.mail.ru/join/Fixture_Code-1", net.Dialer{}, true)
	if err != nil {
		t.Fatal(err)
	}
	calls := map[string]int{}
	solves := 0
	var guestName string
	var requestID string
	p.SetCaptchaSolver(func(ctx context.Context, fields map[string]any) (string, error) {
		solves++
		if fields["error_code"] != float64(14) || fields["captcha_sid"] != "fixture-sid" {
			t.Fatal("handler did not receive the original challenge")
		}
		if calls["guest"] != 1 {
			t.Fatal("handler invoked outside the blocked operation")
		}
		return runPreservedSolver(t, ctx, fields)
	})
	p.client.Transport = challengeTransport(func(r *http.Request) (*http.Response, error) {
		body, _ := io.ReadAll(r.Body)
		var response string
		switch {
		case strings.HasSuffix(r.URL.Path, "auth/guest"):
			var v struct {
				ReqID          string
				SuccessToken   string `json:"success_token"`
				CaptchaSID     string `json:"captcha_sid"`
				CaptchaAttempt string `json:"captcha_attempt"`
				Params         struct {
					Name   string
					Scopes []string
				}
			}
			if decodeErr := json.Unmarshal(body, &v); decodeErr != nil {
				t.Fatal(decodeErr)
			}
			calls["guest"]++
			name := v.Params.Name
			if guestName == "" {
				guestName = name
				requestID = v.ReqID
			}
			if name != guestName || strings.TrimSpace(name) == "" || name == "FreeTurn" {
				t.Fatal("guest identity changed or is not generated")
			}
			if len(v.Params.Scopes) != 1 || v.Params.Scopes[0] != "calls/Fixture_Code-1" {
				t.Fatal("invite scope changed")
			}
			if calls["guest"] == 1 {
				response = `{"error":{"error_code":14,"error_msg":"Captcha needed","redirect_uri":"https://id.vk.ru/captcha?session_token=fixture","captcha_sid":"fixture-sid","captcha_ts":"123","captcha_attempt":"0"}}`
			} else {
				if solves != 1 || v.SuccessToken != "service-confirmation" || v.CaptchaSID != "fixture-sid" || v.CaptchaAttempt != "1" || v.ReqID == "" || v.ReqID != requestID {
					t.Fatal("verification result missing from resumed guest request")
				}
				response = `{"status":{"code":20000},"results":{"token":"guest-token","sn":"guest-id","ts":123}}`
			}
		case strings.HasSuffix(r.URL.Path, "startSession"):
			calls["session"]++
			f, _ := url.ParseQuery(string(body))
			if f.Get("a") != "guest-token" {
				t.Fatal("guest grant was not preserved")
			}
			response = `{"response":{"statusCode":200,"data":{"aimsid":"guest-session"}}}`
		case strings.HasSuffix(r.URL.Path, "getAuthToken"):
			calls["grant"]++
			response = `{"status":{"code":20000},"results":{"token":"call-token","apiServer":"https://calls.okcdn.ru"}}`
		default:
			f, _ := url.ParseQuery(string(body))
			switch f.Get("method") {
			case "auth.anonymLogin":
				calls["call-session"]++
				response = `{"session_key":"call-session"}`
			case "vchat.joinConversationByLink":
				calls["join"]++
				if f.Get("anonymToken") != "call-token" || f.Get("joinLink") != "Fixture_Code-1" {
					t.Fatal("call operation changed")
				}
				response = `{"turn_server":{"username":"fixture","credential":"secret","urls":["turn:relay.example:3478?transport=udp"]}}`
			default:
				t.Fatal("unexpected call request")
			}
		}
		return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(response))}, nil
	})
	creds, err := p.GetCredentials(context.Background(), 1)
	if err != nil || creds.User != "fixture" {
		t.Fatalf("operation did not resume to TURN credentials: %v", err)
	}
	if solves != 1 || calls["guest"] != 2 || calls["session"] != 1 || calls["grant"] != 1 || calls["call-session"] != 1 || calls["join"] != 1 {
		t.Fatalf("unexpected execution: solver %d, steps %v", solves, calls)
	}
}

func TestFormCaptchaPreservesOriginalFields(t *testing.T) {
	body := "method=vchat.joinConversationByLink&session_key=session&joinLink=invite"
	out, err := captchaRetryBody("application/x-www-form-urlencoded", body, map[string]any{"captcha_sid": float64(42), "captcha_ts": "123"}, "accepted")
	if err != nil {
		t.Fatal(err)
	}
	values, _ := url.ParseQuery(out)
	for key, want := range map[string]string{"method": "vchat.joinConversationByLink", "session_key": "session", "joinLink": "invite", "success_token": "accepted", "captcha_sid": "42", "captcha_ts": "123", "captcha_attempt": "1"} {
		if values.Get(key) != want {
			t.Errorf("field %s was not preserved", key)
		}
	}
}

func TestRejectedConfirmationStopsWithoutLoop(t *testing.T) {
	p, _ := New("https://calls.myteam.mail.ru/join/Fixture_Code-1", net.Dialer{}, true)
	requests, solves := 0, 0
	p.SetCaptchaSolver(func(context.Context, map[string]any) (string, error) { solves++; return "rejected", nil })
	p.client.Transport = challengeTransport(func(*http.Request) (*http.Response, error) {
		requests++
		return &http.Response{StatusCode: 200, Body: io.NopCloser(strings.NewReader(`{"error_code":14}`))}, nil
	})
	var reply guestReply
	err := p.postJSON(context.Background(), "guest invitation", "rapi/auth/guest", map[string]any{"reqId": "same-operation"}, &reply)
	if err == nil || requests != 2 || solves != 1 {
		t.Fatalf("retry was not bounded: requests=%d solver=%d err=%v", requests, solves, err)
	}
}
