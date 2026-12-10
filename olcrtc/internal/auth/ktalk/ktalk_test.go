package ktalk

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"unicode/utf8"

	"github.com/openlibrecommunity/olcrtc/internal/auth"
)

const (
	fakeRoom       = "abcdefghijkl"
	fakeConference = "abcdefghijkl_0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	fakeToken      = "tok-0123456789abcdef"
	fakeHost       = "acme.ktalk.ru"
	fakeLink       = "https://acme.ktalk.ru/abcdefghijkl"
)

// fakeBehavior picks what each of the three calls answers; the zero value is
// a healthy space with a room that takes guests.
type fakeBehavior struct {
	contextStatus int    // 0 = 200
	contextTo     string // Location of a 3xx
	sessionStatus int    // 0 = 200
	sessionBody   string // "" = a good answer
	roomStatus    int    // 0 = 200
	roomBody      string // "" = a good answer
}

// request is what one call looked like on the wire.
type request struct {
	method, path string
	header       http.Header
	cookie       bool
	body         map[string]any
}

type fakeService struct {
	srv    *httptest.Server
	mu     sync.Mutex
	calls  []request
	hits   atomic.Int32 // requests to the redirect target
	target *httptest.Server
}

func newFake(t *testing.T, b fakeBehavior) *fakeService {
	t.Helper()
	f := &fakeService{}
	f.target = httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) {
		f.hits.Add(1)
	}))
	t.Cleanup(f.target.Close)
	if b.contextStatus >= 300 && b.contextStatus < 400 {
		b.contextTo = f.target.URL + "/elsewhere"
	}
	mux := http.NewServeMux()
	record := func(r *http.Request) request {
		req := request{method: r.Method, path: r.URL.Path, header: r.Header.Clone()}
		_, err := r.Cookie("ngtoken")
		req.cookie = err == nil
		if r.Body != nil {
			_ = json.NewDecoder(r.Body).Decode(&req.body)
		}
		f.mu.Lock()
		f.calls = append(f.calls, req)
		f.mu.Unlock()
		return req
	}
	mux.HandleFunc("/api/context", func(w http.ResponseWriter, r *http.Request) {
		record(r)
		if b.contextTo != "" {
			w.Header().Set("Location", b.contextTo)
		}
		if b.contextStatus != 0 {
			w.WriteHeader(b.contextStatus)
			_, _ = w.Write([]byte(`{"errorMessage":"nothing here"}`))
			return
		}
		http.SetCookie(w, &http.Cookie{Name: "ngtoken", Value: "n1", Path: "/", HttpOnly: true, SameSite: http.SameSiteLaxMode}) //nolint:gosec // plain-http fake: a Secure cookie would not come back
		_, _ = w.Write([]byte(`{}`))
	})
	mux.HandleFunc("/api/authorize/session", func(w http.ResponseWriter, r *http.Request) {
		record(r)
		if b.sessionStatus != 0 {
			w.WriteHeader(b.sessionStatus)
			return
		}
		body := b.sessionBody
		if body == "" {
			body = `{"token":"` + fakeToken + `","expiresIn":529000}`
		}
		_, _ = w.Write([]byte(body))
	})
	mux.HandleFunc("/api/rooms/", func(w http.ResponseWriter, r *http.Request) {
		record(r)
		if b.roomStatus != 0 {
			w.WriteHeader(b.roomStatus)
			_, _ = w.Write([]byte(`{"roomName":"` + fakeRoom + `"}`))
			return
		}
		body := b.roomBody
		if body == "" {
			body = `{"roomName":"` + fakeRoom + `","allowAnonymous":true,"conferenceId":"` + fakeConference + `"}`
		}
		_, _ = w.Write([]byte(body))
	})
	f.srv = httptest.NewServer(mux)
	t.Cleanup(f.srv.Close)
	return f
}

func (f *fakeService) issue(cfg auth.Config) (auth.Credentials, error) {
	if cfg.RoomURL == "" {
		cfg.RoomURL = fakeLink
	}
	return Provider{apiBase: f.srv.URL}.Issue(context.Background(), cfg)
}

func TestParseLinkShapes(t *testing.T) {
	good := []string{
		"acme.ktalk.ru/abcdefghijkl",
		"https://acme.ktalk.ru/abcdefghijkl",
		"HTTPS://ACME.KTalk.RU/abcdefghijkl",
		"https://acme.ktalk.ru/abcdefghijkl/",
		"https://acme.ktalk.ru/abcdefghijkl?utm_source=x#top",
		"  https://acme.ktalk.ru/abcdefghijkl  ",
		"acme.ktalk.ru/abcdefghijkl?next=https://x",
		"https://acme.ktalk.ru/abcdefghijkl#https://x",
	}
	for _, in := range good {
		host, room, err := parseLink(in)
		if err != nil || host != fakeHost || room != fakeRoom {
			t.Errorf("parseLink(%q) = %q, %q, %v", in, host, room, err)
		}
	}
	host, room, err := parseLink("https://acme-2.ktalk.ru/abcdefghijkl")
	if err != nil || host != "acme-2.ktalk.ru" || room != fakeRoom {
		t.Errorf("hyphenated label: %q, %q, %v", host, room, err)
	}

	bad := []string{
		"http://acme.ktalk.ru/abcdefghijkl",
		"ftp://acme.ktalk.ru/abcdefghijkl",
		"https://ktalk.ru/abcdefghijkl",
		"https://a.b.ktalk.ru/abcdefghijkl",
		"https://acme.ktalk.ru.example.org/abcdefghijkl",
		"https://acmektalk.ru/abcdefghijkl",
		"https://acme.ktalk.ru:8443/abcdefghijkl",
		"https://user@acme.ktalk.ru/abcdefghijkl",
		"https://-acme.ktalk.ru/abcdefghijkl",
		"https://acme_x.ktalk.ru/abcdefghijkl",
		"https://acme.ktalk.ru/",
		"https://acme.ktalk.ru/abc/def",
		"https://acme.ktalk.ru/ab",
	}
	for _, in := range bad {
		_, _, err := parseLink(in)
		if !errors.Is(err, ErrInvalidRoomURL) {
			t.Errorf("parseLink(%q) err = %v, want ErrInvalidRoomURL", in, err)
			continue
		}
		if strings.Contains(err.Error(), "acme") || strings.Contains(err.Error(), fakeRoom) {
			t.Errorf("parseLink(%q) text quotes the input: %v", in, err)
		}
	}
	if _, _, err := parseLink(""); !errors.Is(err, auth.ErrRoomIDRequired) {
		t.Errorf("parseLink(\"\") err = %v, want ErrRoomIDRequired", err)
	}
}

func TestIssueRunsTheGuestPath(t *testing.T) {
	f := newFake(t, fakeBehavior{})
	creds, err := f.issue(auth.Config{Name: "n"})
	if err != nil {
		t.Fatal(err)
	}
	got := make([]string, 0, len(f.calls))
	for _, c := range f.calls {
		got = append(got, c.method+" "+c.path)
	}
	want := "GET /api/context|POST /api/authorize/session|GET /api/rooms/" + fakeRoom
	if strings.Join(got, "|") != want {
		t.Fatalf("calls %v, want %s", got, want)
	}
	session, lookup := f.calls[1], f.calls[2]
	if !session.cookie {
		t.Error("the cookie of /api/context was not sent on")
	}
	if session.body["consentOnCreate"] != any(true) || session.body["name"] != "n" {
		t.Errorf("session body %v", session.body)
	}
	secret, _ := session.body["anonymousSecret"].(string)
	if !regexp.MustCompile(`^[A-Za-z0-9]{15}$`).MatchString(secret) {
		t.Errorf("anonymousSecret = %q", secret)
	}
	if lookup.header.Get("Authorization") != "Session "+fakeToken {
		t.Errorf("room Authorization = %q", lookup.header.Get("Authorization"))
	}
	wantCreds := auth.Credentials{
		URL:   fakeHost,
		Token: fakeToken,
		Extra: map[string]string{
			CredentialKeyRoom:   fakeConference,
			CredentialKeySignal: "wss://acme.ktalk.ru/jitsi/xmpp-websocket?sessionToken=" + fakeToken,
			CredentialKeyFrame:  FrameSequenced,
		},
	}
	if creds.URL != wantCreds.URL || creds.Token != wantCreds.Token || len(creds.Extra) != 3 {
		t.Fatalf("creds %+v", creds)
	}
	for k, v := range wantCreds.Extra {
		if creds.Extra[k] != v {
			t.Errorf("Extra[%q] = %q, want %q", k, creds.Extra[k], v)
		}
	}
}

func TestEveryCallCarriesOneBrowser(t *testing.T) {
	f := newFake(t, fakeBehavior{})
	if _, err := f.issue(auth.Config{}); err != nil {
		t.Fatal(err)
	}
	if len(f.calls) != 3 {
		t.Fatalf("%d calls", len(f.calls))
	}
	for _, key := range []string{"User-Agent", "Accept-Language", "Origin", "Referer"} {
		for _, c := range f.calls[1:] {
			if c.header.Get(key) != f.calls[0].header.Get(key) {
				t.Errorf("%s differs: %q vs %q", key, c.header.Get(key), f.calls[0].header.Get(key))
			}
		}
	}
	first := f.calls[0].header
	if first.Get("User-Agent") != UserAgent || first.Get("Accept-Language") != AcceptLanguage {
		t.Errorf("identity %q / %q", first.Get("User-Agent"), first.Get("Accept-Language"))
	}
	if first.Get("Origin") != "https://"+fakeHost || first.Get("Referer") != "https://"+fakeHost+"/" {
		t.Errorf("Origin %q Referer %q", first.Get("Origin"), first.Get("Referer"))
	}
	for _, c := range f.calls {
		if c.header.Get("Sec-Fetch-Mode") != "cors" {
			t.Errorf("%s: Sec-Fetch-Mode %q", c.path, c.header.Get("Sec-Fetch-Mode"))
		}
	}
	if f.calls[1].header.Get("Content-Type") != "application/json" {
		t.Errorf("POST Content-Type %q", f.calls[1].header.Get("Content-Type"))
	}
}

func TestIssueSortsFailuresIntoThreeClasses(t *testing.T) {
	rows := []struct {
		name string
		b    fakeBehavior
		want error
	}{
		{"room 404", fakeBehavior{roomStatus: 404}, ErrGuestsRefused},
		{"room 403", fakeBehavior{roomStatus: 403}, ErrGuestsRefused},
		{"room closed to guests", fakeBehavior{roomBody: `{"allowAnonymous":false,"conferenceId":"x"}`}, ErrGuestsRefused},
		{"session 403", fakeBehavior{sessionStatus: 403}, ErrGuestsRefused},
		{"context 404", fakeBehavior{contextStatus: 404}, ErrSpaceUnknown},
		{"context 302", fakeBehavior{contextStatus: 302}, ErrSpaceUnknown},
		{"context 500", fakeBehavior{contextStatus: 500}, ErrUnreachable},
		{"room 503", fakeBehavior{roomStatus: 503}, ErrUnreachable},
		{"context 429", fakeBehavior{contextStatus: 429}, ErrUnreachable},
		{"session 429", fakeBehavior{sessionStatus: 429}, ErrUnreachable},
		{"room 429", fakeBehavior{roomStatus: 429}, ErrUnreachable},
		{"room 408", fakeBehavior{roomStatus: 408}, ErrUnreachable},
		{"session 500 (guard)", fakeBehavior{sessionStatus: 500}, ErrUnreachable},
		{"session 302 (guard)", fakeBehavior{sessionStatus: 302}, ErrUnreachable},
		{"room 302 (guard)", fakeBehavior{roomStatus: 302}, ErrUnreachable},
		{"session 204 (guard)", fakeBehavior{sessionStatus: 204}, ErrUnreachable},
		{"session without token", fakeBehavior{sessionBody: `{"expiresIn":1}`}, ErrUnreachable},
		{"session with a odd token", fakeBehavior{sessionBody: `{"token":"a b"}`}, ErrUnreachable},
		{"room without conferenceId", fakeBehavior{roomBody: `{"allowAnonymous":true}`}, ErrUnreachable},
		{"room with HTML", fakeBehavior{roomBody: `<html></html>`}, ErrUnreachable},
	}
	classes := []error{ErrGuestsRefused, ErrSpaceUnknown, ErrUnreachable}
	check := func(name string, err, want error) {
		t.Helper()
		if !errors.Is(err, want) {
			t.Errorf("%s: err = %v, want %v", name, err, want)
		}
		for _, other := range classes {
			if !errors.Is(other, want) && errors.Is(err, other) {
				t.Errorf("%s: also matches %v", name, other)
			}
		}
	}
	for _, row := range rows {
		f := newFake(t, row.b)
		_, err := f.issue(auth.Config{})
		check(row.name, err, row.want)
		if row.b.contextStatus == 302 && f.hits.Load() != 0 {
			t.Errorf("%s: the redirect target was asked %d times", row.name, f.hits.Load())
		}
	}
	f := newFake(t, fakeBehavior{})
	f.srv.Close()
	_, err := f.issue(auth.Config{})
	check("closed server", err, ErrUnreachable)
}

type failingLookup struct{}

func (failingLookup) LookupIP(context.Context, string, string) ([]net.IP, error) {
	return nil, &net.DNSError{Name: fakeHost, Err: "no such host"}
}

func TestIssueErrorsNameNoSpaceOrRoom(t *testing.T) {
	_, err := Provider{}.Issue(context.Background(), auth.Config{RoomURL: fakeLink, Resolver: failingLookup{}})
	if err == nil {
		t.Fatal("no error")
	}
	if strings.Contains(err.Error(), "acme") || strings.Contains(err.Error(), fakeRoom) {
		t.Errorf("DNS failure names the space: %v", err)
	}
	if !errors.As(err, new(*net.DNSError)) {
		t.Errorf("the DNS error is not in the chain: %v", err)
	}
	if !errors.Is(err, ErrUnreachable) {
		t.Errorf("DNS failure is not unreachable: %v", err)
	}

	f := newFake(t, fakeBehavior{roomStatus: 403})
	_, err = f.issue(auth.Config{})
	if !errors.Is(err, ErrGuestsRefused) {
		t.Fatalf("err = %v", err)
	}
	if strings.Contains(err.Error(), "acme") || strings.Contains(err.Error(), fakeRoom) {
		t.Errorf("a room answer's body reached the error: %v", err)
	}
}

func TestTheNameIsCutToSixtyFourRunes(t *testing.T) {
	long := strings.Repeat("ж", 70)
	f := newFake(t, fakeBehavior{})
	if _, err := f.issue(auth.Config{Name: long}); err != nil {
		t.Fatal(err)
	}
	got, _ := f.calls[1].body["name"].(string)
	if got != strings.Repeat("ж", 64) || !utf8.ValidString(got) {
		t.Errorf("name = %q (%d runes)", got, utf8.RuneCountInString(got))
	}
	f = newFake(t, fakeBehavior{})
	if _, err := f.issue(auth.Config{}); err != nil {
		t.Fatal(err)
	}
	if got, _ := f.calls[1].body["name"].(string); got != "Guest" {
		t.Errorf("empty name arrived as %q", got)
	}
}

func TestProviderIsAJitsiFeeder(t *testing.T) {
	if (Provider{}).Engine() != "jitsi" || (Provider{}).DefaultServiceURL() != "" {
		t.Fatal("engine or default URL")
	}
}
