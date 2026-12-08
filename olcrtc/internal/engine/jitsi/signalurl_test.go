package jitsi

import (
	"context"
	"crypto/tls"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/gorilla/websocket"

	"github.com/openlibrecommunity/olcrtc/internal/auth/ktalk"
	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

// ai-generated: whole file (Kontur Talk engine, Task 2): a session whose
// credentials carry a signalling URL answers config.js itself.

const (
	fakeTalkHost   = "acme.ktalk.ru"
	fakeConference = "abcdefghijkl_0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	fakeSignal     = "wss://" + fakeTalkHost + "/jitsi/xmpp-websocket?sessionToken=tok-0123456789abcdef"
)

// fakeTalk is a Kontur Talk space for tests: a TLS server that serves a
// fakeJitsi and the signalling WebSocket at /jitsi/xmpp-websocket, and a
// client that reaches it under any host name.
type fakeTalk struct {
	// Client dials every address to the fake and skips certificate checks,
	// so https://acme.ktalk.ru/... and wss://acme.ktalk.ru/... reach it.
	Client *http.Client

	f        *fakeJitsi
	leaves   atomic.Int32
	joined   atomic.Int32 // self-presences confirmed
	mu       sync.Mutex
	queries  []string
	upgrades []http.Header
	refuse   int
	failDial bool
}

// newFakeTalk starts the fake over f and closes it with the test.
func newFakeTalk(t *testing.T, f *fakeJitsi) *fakeTalk {
	t.Helper()
	ft := &fakeTalk{f: f}
	record := func(w http.ResponseWriter, r *http.Request) {
		ft.mu.Lock()
		ft.queries = append(ft.queries, r.URL.RawQuery)
		ft.upgrades = append(ft.upgrades, r.Header.Clone())
		status := ft.refuse
		ft.mu.Unlock()
		if status != 0 {
			http.Error(w, http.StatusText(status), status)
			return
		}
		f.stream(w, r)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/jitsi/xmpp-websocket", record)
	mux.HandleFunc("/xmpp-websocket", record)
	mux.Handle("/", f)
	srv := httptest.NewTLSServer(mux)
	t.Cleanup(srv.Close)
	addr := srv.Listener.Addr().String()
	ft.Client = &http.Client{
		Timeout: 30 * time.Second,
		Transport: &http.Transport{
			TLSClientConfig: &tls.Config{InsecureSkipVerify: true}, //nolint:gosec // test fake with a self-signed certificate
			DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
				ft.mu.Lock()
				fail := ft.failDial
				ft.mu.Unlock()
				if fail {
					return nil, &net.DNSError{Name: fakeTalkHost, Err: "no such host"}
				}
				var d net.Dialer
				return d.DialContext(ctx, network, addr)
			},
		},
	}
	t.Cleanup(ft.Client.CloseIdleConnections)
	return ft
}

// Queries is the RawQuery of each WebSocket upgrade the fake received.
func (ft *fakeTalk) Queries() []string {
	ft.mu.Lock()
	defer ft.mu.Unlock()
	return slices.Clone(ft.queries)
}

// Upgrades is the headers of each WebSocket upgrade the fake received.
func (ft *fakeTalk) Upgrades() []http.Header {
	ft.mu.Lock()
	defer ft.mu.Unlock()
	return slices.Clone(ft.upgrades)
}

// RefuseUpgrade makes every later upgrade answer with HTTP status.
func (ft *fakeTalk) RefuseUpgrade(status int) {
	ft.mu.Lock()
	defer ft.mu.Unlock()
	ft.refuse = status
}

// FailDial makes every later dial fail as a DNS lookup of the space host
// that found nothing.
func (ft *fakeTalk) FailDial() {
	ft.mu.Lock()
	defer ft.mu.Unlock()
	ft.failDial = true
}

// AcceptJoin makes every later stream run the guest login through to a
// joined room, as the library reads it, and confirm every leave at once.
func (ft *fakeTalk) AcceptJoin() {
	ft.f.mu.Lock()
	defer ft.f.mu.Unlock()
	ft.f.login = ft.serveLogin
}

// Leaves is how many MUC leaves the fake has confirmed.
func (ft *fakeTalk) Leaves() int { return int(ft.leaves.Load()) }

// Joined is how many joins the fake has confirmed.
func (ft *fakeTalk) Joined() int { return int(ft.joined.Load()) }

// serveLogin answers one stream: the ANONYMOUS login, the focus, the
// extdisco refusal, the self-presence and every leave.
func (ft *fakeTalk) serveLogin(conn *websocket.Conn) {
	say := func(s string) { _ = conn.WriteMessage(websocket.TextMessage, []byte(s)) }
	read := func(substr string) (string, bool) {
		for {
			_, m, err := conn.ReadMessage()
			if err != nil {
				return "", false
			}
			if strings.Contains(string(m), substr) {
				return string(m), true
			}
		}
	}
	const features = "<stream:features xmlns:stream='http://etherx.jabber.org/streams'>"
	say(features + "<mechanisms xmlns='urn:ietf:params:xml:ns:xmpp-sasl'>" +
		"<mechanism>ANONYMOUS</mechanism></mechanisms></stream:features>")
	steps := []struct{ wait, reply string }{
		{"<auth", "<success xmlns='urn:ietf:params:xml:ns:xmpp-sasl'/>"},
		{"<open", "<open xmlns='urn:ietf:params:xml:ns:xmpp-framing' version='1.0'/>" + features + "</stream:features>"},
		{"bind_1", "<iq type='result' id='bind_1' xmlns='jabber:client'><bind xmlns='urn:ietf:params:xml:ns:xmpp-bind'>" +
			"<jid>cli00001@meet.jitsi/r</jid></bind></iq>"},
		{"sess_1", "<iq type='result' id='sess_1' xmlns='jabber:client'/>"},
		{"<enable", "<enabled xmlns='urn:xmpp:sm:3'/>"},
	}
	for _, st := range steps {
		if _, ok := read(st.wait); !ok {
			return
		}
		say(st.reply)
	}
	for {
		_, m, err := conn.ReadMessage()
		if err != nil {
			return
		}
		msg := string(m)
		switch {
		case strings.Contains(msg, "focus_1"):
			say("<iq type='result' id='focus_1' xmlns='jabber:client'>" +
				"<conference xmlns='http://jitsi.org/protocol/focus' ready='true'/></iq>")
		case strings.Contains(msg, "disco_1"):
			say("<iq id='disco_1' type='error' xmlns='jabber:client'/>")
		case strings.Contains(msg, `type="unavailable"`):
			ft.leaves.Add(1)
			_, rest, _ := strings.Cut(msg, `to="`)
			to, _, _ := strings.Cut(rest, `"`)
			say("<presence from='" + to + "' type='unavailable' xmlns='jabber:client'/>")
		case strings.HasPrefix(msg, "<presence"):
			ft.joined.Add(1)
			_, rest, _ := strings.Cut(msg, `to="`)
			to, _, _ := strings.Cut(rest, `"`)
			say("<presence from='" + to + "' xmlns='jabber:client'>" +
				"<x xmlns='http://jabber.org/protocol/muc#user'><status code='110'/></x></presence>")
		}
	}
}

// A plain session, without a signalling URL, still asks the host for its
// config.js. Guard: passes before and after the signal URL exists.
func TestAPlainSessionStillAsksForConfigJS(t *testing.T) {
	f := &fakeJitsi{serves: fallbackXMPPDomain}
	ft := newFakeTalk(t, f)
	s := &Session{
		host: fakeTalkHost, room: fakeConference, name: defaultNick, httpClient: ft.Client,
		configJSLimits: testLimits,
	}
	jSess, err := s.joinMUC(t.Context())
	if err == nil {
		_ = jSess.Close()
		t.Fatal("joinMUC succeeded against a server that cannot finish a login")
	}
	f.mu.Lock()
	configs := f.configs
	f.mu.Unlock()
	if configs < 1 {
		t.Errorf("config.js asked %d times, want at least once", configs)
	}
	for _, q := range ft.Queries() {
		if strings.Contains(q, "sessionToken") {
			t.Errorf("a plain session sent %q", q)
		}
	}
}

func TestConfigJSWithASignalURLSynthesisesTheConfigOffline(t *testing.T) {
	c := newConfigJS(roundTripFunc(func(*http.Request) (*http.Response, error) {
		t.Error("a synthesised config.js touched the network")
		return nil, errors.New("offline")
	}), false, testLimits)
	c.signal = fakeSignal

	status, body := libraryRead(t, &http.Client{Transport: c}, "https://"+fakeTalkHost+"/config.js")
	if status != http.StatusOK {
		t.Fatalf("HTTP %d, want 200", status)
	}
	if got := libraryDomain([]byte(body)); got != fallbackXMPPDomain {
		t.Fatalf("domain %q, want %q", got, fallbackXMPPDomain)
	}
	for _, line := range []string{
		"config.hosts.muc = 'muc.meet.jitsi';",
		"config.websocket = '" + fakeSignal + "';",
	} {
		if !strings.Contains(body, line) {
			t.Errorf("config.js lacks %q:\n%s", line, body)
		}
	}
	if c.failure() != "" || c.domain() != fallbackXMPPDomain {
		t.Fatalf("failure %q domain %q", c.failure(), c.domain())
	}
}

// joinSignalSession joins a signal session against a fake space and returns
// the fake and what the fakeJitsi saw.
func joinSignalSession(t *testing.T) (*fakeTalk, []string, int) {
	t.Helper()
	f := &fakeJitsi{serves: fallbackXMPPDomain}
	ft := newFakeTalk(t, f)
	s := &Session{
		host: fakeTalkHost, room: fakeConference, name: defaultNick, httpClient: ft.Client,
		signalURL: fakeSignal,
	}
	jSess, err := s.joinMUC(t.Context())
	if err == nil {
		_ = jSess.Close()
		t.Fatal("joinMUC succeeded against a server that cannot finish a login")
	}
	if !strings.Contains(err.Error(), "anonymous") {
		t.Fatalf("joinMUC error = %v, want the fake's login refusal", err)
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	return ft, slices.Clone(f.opens), f.configs
}

// The whole path: the unmodified library, handed only the synthesised
// config.js, dials the signalling URL with its room appended, opens the
// stream to meet.jitsi and never asks the host for a config.js.
func TestJoinMUCDialsTheSignalURLWithTheRoomAppended(t *testing.T) {
	ft, opens, configs := joinSignalSession(t)
	if configs != 0 {
		t.Errorf("the host's config.js was asked %d times", configs)
	}
	if !slices.Equal(opens, []string{fallbackXMPPDomain}) {
		t.Errorf("stream opened to %q, want only %q", opens, fallbackXMPPDomain)
	}
	want := "sessionToken=tok-0123456789abcdef&room=" + fakeConference
	if q := ft.Queries(); len(q) != 1 || q[0] != want {
		t.Errorf("signalling queries %q, want [%q]", q, want)
	}
}

// The guest path (the provider) and the signalling (the library) must look
// like one browser: this fails if their identities ever part.
func TestTheGuestPathAndTheSignallingShareOneBrowser(t *testing.T) {
	ft, _, _ := joinSignalSession(t)
	ups := ft.Upgrades()
	if len(ups) != 1 {
		t.Fatalf("%d upgrades, want 1", len(ups))
	}
	if got := ups[0].Get("User-Agent"); got != ktalk.UserAgent {
		t.Errorf("User-Agent %q, want %q", got, ktalk.UserAgent)
	}
	if got := ups[0].Get("Accept-Language"); got != ktalk.AcceptLanguage {
		t.Errorf("Accept-Language %q, want %q", got, ktalk.AcceptLanguage)
	}
}

func TestNewTakesTheSignalURLFromTheCredentials(t *testing.T) {
	sess, err := New(t.Context(), engine.Config{
		URL: fakeTalkHost, Extra: map[string]string{"room": fakeConference, "signal": fakeSignal},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = sess.Close() }()
	if got := sess.(*Session).signalURL; got != fakeSignal {
		t.Fatalf("signalURL %q", got)
	}
}

func TestNewRefusesASignalURLThatCouldLeaveItsQuotes(t *testing.T) {
	rows := map[string]string{
		"a quote and a second assignment": "wss://x/y?a=b';config.hosts.domain='evil",
		"a double quote":                  `wss://x/y?a="b`,
		"a backslash":                     `wss://x/y?a=b\c`,
		"a newline":                       "wss://x/y?a=b\nconfig.hosts.domain='z'",
		"a space":                         "wss://x/y?a=b c",
		"a semicolon":                     "wss://x/y?a=b;c",
		"a comma":                         "wss://x/y?a=b,c",
		"an angle bracket":                "wss://x/y?a=</script>",
		"a control byte":                  "wss://x/y?a=b\x01",
		"a delete byte":                   "wss://x/y?a=b\x7f",
		"not wss":                         "ws://acme.ktalk.ru/x",
		"no host":                         "wss:///x",
		"https":                           "https://acme.ktalk.ru/x",
	}
	for name, signal := range rows {
		t.Run(name, func(t *testing.T) {
			_, err := New(t.Context(), engine.Config{
				URL: fakeTalkHost, Extra: map[string]string{"room": fakeConference, "signal": signal},
			})
			if !errors.Is(err, ErrSignalURL) {
				t.Fatalf("err = %v, want ErrSignalURL", err)
			}
			for _, leak := range []string{signal, "evil", "acme", "tok-"} {
				if strings.Contains(err.Error(), leak) {
					t.Errorf("the error %q echoes %q", err, leak)
				}
			}
		})
	}
}

// The brief's own fixture URL passes the check.
func TestNewAcceptsTheCredentialsSignalURL(t *testing.T) {
	sess, err := New(t.Context(), engine.Config{
		URL: fakeTalkHost, Extra: map[string]string{"room": fakeConference, "signal": fakeSignal},
	})
	if err != nil {
		t.Fatalf("New refused the fixture URL: %v", err)
	}
	_ = sess.Close()
}
