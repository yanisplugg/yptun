package dion

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"

	"github.com/openlibrecommunity/olcrtc/internal/auth"
)

const testSlug = "abc-def-ghi"

func TestParseRoom(t *testing.T) {
	for in, want := range map[string]string{
		"abc-def-ghi": testSlug,
		"https://dion.vc/event/abc-def-ghi?showWeb=true": testSlug,
		"https://dion.vc/event/abc-def-ghi":              testSlug,
		"dion://abc-def-ghi":                             testSlug,
		"":                                               "",
		"https://example.com/x":                          "",
		"https://example.com/event/abc-def-ghi":          "",
	} {
		if got := ParseRoom(in); got != want {
			t.Errorf("ParseRoom(%q) = %q, want %q", in, got, want)
		}
	}
}

type fake struct {
	mu       sync.Mutex
	lookup   func(w http.ResponseWriter)
	register func(w http.ResponseWriter)
	body     map[string]any
	headers  []http.Header
}

func (f *fake) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.headers = append(f.headers, r.Header.Clone())
	switch r.Method + " " + r.URL.Path {
	case "GET /conference/v1/events/slug/" + testSlug:
		f.lookup(w)
	case "POST /platform/v1/users/register/guest":
		raw, _ := io.ReadAll(r.Body)
		_ = json.Unmarshal(raw, &f.body)
		f.register(w)
	default:
		w.WriteHeader(http.StatusTeapot)
	}
}

func reply(code int, body string) func(http.ResponseWriter) {
	return func(w http.ResponseWriter) {
		w.WriteHeader(code)
		_, _ = io.WriteString(w, body)
	}
}

func setup(t *testing.T) (*fake, *httptest.Server) {
	t.Helper()
	f := &fake{
		lookup:   reply(200, `{"id":"ev1","slug":"abc-def-ghi"}`),
		register: reply(201, `{"access_token":"t1"}`),
	}
	srv := httptest.NewServer(f)
	t.Cleanup(srv.Close)
	return f, srv
}

func issue(srv *httptest.Server, name string) (auth.Credentials, error) {
	return Provider{api: srv.URL}.Issue(context.Background(), auth.Config{RoomURL: testSlug, Name: name})
}

func TestIssueRegistersAGuest(t *testing.T) {
	f, srv := setup(t)
	c, err := issue(srv, "Bob")
	if err != nil {
		t.Fatal(err)
	}
	if c.Token != "t1" || c.Extra["event_id"] != "ev1" || c.Extra["slug"] != testSlug || c.Extra["api"] != srv.URL {
		t.Fatalf("credentials: %+v", c)
	}
	if c.URL != "https://dion.vc/event/abc-def-ghi" {
		t.Fatalf("url: %s", c.URL)
	}
	if f.body["event_id"] != "ev1" || f.body["name"] != "Bob" || len(f.body) != 2 {
		t.Fatalf("register body: %v", f.body)
	}
	if len(f.headers) != 2 {
		t.Fatalf("requests: %d", len(f.headers))
	}
	ids := map[string]bool{}
	for _, h := range f.headers {
		if h.Get("D-Browser-Type") != "Chrome" || h.Get("User-Agent") != userAgent ||
			h.Get("Origin") != "https://dion.vc" || h.Get("D-Screen-Width") != "1920" {
			t.Errorf("identity missing: %v", h)
		}
		ids[h.Get("X-Request-ID")] = true
	}
	if len(ids) != 2 || ids[""] {
		t.Errorf("X-Request-ID must be fresh per request: %v", ids)
	}
	if f.headers[1].Get("Content-Type") != "application/json" {
		t.Error("register lacks Content-Type")
	}
}

func TestIssueRoomGone(t *testing.T) {
	f, srv := setup(t)
	f.lookup = reply(404, `{"code":404}`)
	if _, err := issue(srv, "x"); !errors.Is(err, ErrRoomGone) {
		t.Fatalf("err = %v", err)
	}
}

func TestIssueRefusedGuest(t *testing.T) {
	f, srv := setup(t)
	f.register = reply(403, `{"code":403,"access_token":"secret-tok"}`)
	_, err := issue(srv, "x")
	if err == nil || errors.Is(err, ErrRoomGone) {
		t.Fatalf("err = %v", err)
	}
	if strings.Contains(err.Error(), "secret-tok") || strings.Contains(err.Error(), "t1") {
		t.Fatalf("error holds a token: %v", err)
	}
}

func TestIssueNameDefault(t *testing.T) {
	f, srv := setup(t)
	if _, err := issue(srv, ""); err != nil {
		t.Fatal(err)
	}
	if f.body["name"] != "Guest" {
		t.Fatalf("name: %v", f.body["name"])
	}
}

func TestIssueNoRoom(t *testing.T) {
	_, err := Provider{}.Issue(context.Background(), auth.Config{RoomURL: "https://example.com/x"})
	if !errors.Is(err, auth.ErrRoomIDRequired) {
		t.Fatalf("err = %v", err)
	}
}

// A transport failure is a *url.Error that names the request URL, which holds
// the room's slug: it must not reach the logs.
func TestIssueTransportErrorHoldsNoSlug(t *testing.T) {
	_, srv := setup(t)
	srv.Close()
	_, err := issue(srv, "x")
	if err == nil {
		t.Fatal("issue against a closed API succeeded")
	}
	if strings.Contains(err.Error(), testSlug) || strings.Contains(err.Error(), "/events/slug/") {
		t.Fatalf("error holds the request URL: %v", err)
	}
}
