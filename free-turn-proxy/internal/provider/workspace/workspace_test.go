package workspace

import (
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/samosvalishe/free-turn-proxy/internal/provider"
)

func TestCredentialsRecoverAfterTemporaryFailure(t *testing.T) {
	for _, tc := range []struct {
		name   string
		status int
		err    error
	}{
		{name: "network timeout", err: context.DeadlineExceeded},
		{name: "HTTP unavailable", status: http.StatusServiceUnavailable},
	} {
		t.Run(tc.name, func(t *testing.T) {
			p, err := New("https://calls.myteam.mail.ru/join/fixture", net.Dialer{}, true)
			if err != nil {
				t.Fatal(err)
			}
			ctx := context.Background()
			requests := 0
			p.client.Transport = challengeTransport(func(r *http.Request) (*http.Response, error) {
				requests++
				if requests == 1 {
					if tc.err != nil {
						return nil, tc.err
					}
					return &http.Response{StatusCode: tc.status, Body: http.NoBody}, nil
				}
				var body string
				switch {
				case strings.HasSuffix(r.URL.Path, "auth/guest"):
					body = `{"status":{"code":20000},"results":{"token":"guest-token","sn":"guest-id","ts":123}}`
				case strings.HasSuffix(r.URL.Path, "startSession"):
					body = `{"response":{"statusCode":200,"data":{"aimsid":"guest-session"}}}`
				case strings.HasSuffix(r.URL.Path, "getAuthToken"):
					body = `{"status":{"code":20000},"results":{"token":"call-token","apiServer":"https://calls.okcdn.ru"}}`
				default:
					if parseErr := r.ParseForm(); parseErr != nil {
						t.Fatal(parseErr)
					}
					switch r.Form.Get("method") {
					case "auth.anonymLogin":
						body = `{"session_key":"call-session"}`
					case "vchat.joinConversationByLink":
						body = `{"turn_server":{"username":"fixture","credential":"secret","urls":["turn:relay.example:3478?transport=udp"]}}`
					default:
						t.Fatal("unexpected call method")
					}
				}
				return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(body))}, nil
			})
			for stream := range 2 {
				_, retryErr := p.GetCredentials(ctx, stream)
				if !errors.Is(retryErr, errTemporaryRequest) || errors.Is(retryErr, provider.ErrFatalNoStreams) {
					t.Fatalf("stream %d: expected a retryable error, got %v", stream, retryErr)
				}
			}
			if requests != 1 {
				t.Fatalf("streams sent %d requests during cooldown, want 1", requests)
			}
			p.retryAt = time.Time{}
			creds, err := p.GetCredentials(ctx, 1)
			if err != nil || creds.User != "fixture" {
				t.Fatalf("same provider did not recover to TURN credentials: %v", err)
			}
		})
	}
}

func TestCredentialsKeepPermanentRejectionTerminal(t *testing.T) {
	p, err := New("https://calls.myteam.mail.ru/join/fixture", net.Dialer{}, true)
	if err != nil {
		t.Fatal(err)
	}
	requests := 0
	p.client.Transport = challengeTransport(func(*http.Request) (*http.Response, error) {
		requests++
		return &http.Response{StatusCode: http.StatusForbidden, Body: http.NoBody}, nil
	})
	for stream := range 2 {
		if _, err := p.GetCredentials(context.Background(), stream); !errors.Is(err, provider.ErrFatalNoStreams) {
			t.Fatalf("expected terminal error, got %v", err)
		}
	}
	if requests != 1 {
		t.Fatalf("sent %d requests after permanent rejection, want 1", requests)
	}
}

func TestInviteValidation(t *testing.T) {
	for _, link := range []string{
		"http://calls.myteam.mail.ru/join/fixture",
		"https://calls.myteam.mail.ru.example/join/fixture",
		"https://user@calls.myteam.mail.ru/join/fixture",
		"https://calls.myteam.mail.ru/join/fixture%2Fextra",
		"https://calls.myteam.mail.ru/join/",
	} {
		if _, err := New(link, net.Dialer{}, true); err == nil {
			t.Errorf("accepted invalid invite %q", link)
		}
	}
	p, err := New("https://calls.myteam.mail.ru/join/Fixture_Code-1", net.Dialer{}, true)
	if err != nil || p.code != "Fixture_Code-1" {
		t.Fatalf("valid invite did not produce its own call code: %v", err)
	}
	if strings.TrimSpace(p.guestName) == "" || strings.Contains(p.guestName, "FreeTurn") {
		t.Fatal("expected an existing generator guest name")
	}
}

func TestTURNTransportSelection(t *testing.T) {
	var reply callsReply
	reply.TURN.Username, reply.TURN.Credential = "fixture", "fixture"
	reply.TURN.URLs = []string{
		"stun:example.test:3478",
		"turn:udp.example.test:3478?transport=udp",
		"turn:tcp.example.test:3478?transport=tcp",
		"turn:[2001:db8::1]:3478",
	}
	creds, err := turnCredentials(reply, true)
	want := []string{"udp.example.test:3478", "[2001:db8::1]:3478"}
	if err != nil || !reflect.DeepEqual(creds.ServerAddrs, want) {
		t.Fatalf("got addresses %v and error %v, want %v", creds.ServerAddrs, err, want)
	}
}
