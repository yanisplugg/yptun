package jitsi

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/zarazaex69/j"

	"github.com/openlibrecommunity/olcrtc/internal/auth/ktalk"
	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

// ai-generated: whole file (Kontur Talk engine, Task 3): fresh credentials
// before every rejoin and every full reconnect.

const fakeOriginalToken = "tok-0123456789abcdef"

// issuer stands in for engine.Config.Refresh: each call issues the next
// token (tok-2…, tok-3…) and conference (abcdefghijkl_<64 hex>).
type issuer struct {
	mu    sync.Mutex
	calls int
}

func (i *issuer) token(n int) string { return fmt.Sprintf("tok-%d123456789abcdef", n) }

func (i *issuer) conference(n int) string {
	return fmt.Sprintf("abcdefghijkl_%064x", n)
}

func (i *issuer) refresh(context.Context) (engine.Credentials, error) {
	i.mu.Lock()
	defer i.mu.Unlock()
	i.calls++
	n := i.calls + 1
	return engine.Credentials{
		URL: fakeTalkHost,
		Extra: map[string]string{
			credentialKeyRoom: i.conference(n),
			credentialKeySignal: "wss://" + fakeTalkHost +
				"/jitsi/xmpp-websocket?sessionToken=" + i.token(n),
		},
	}, nil
}

func (i *issuer) Calls() int {
	i.mu.Lock()
	defer i.mu.Unlock()
	return i.calls
}

// newSignalSession is a signal session from New against a fake space, with
// refresh as its Refresh (nil for none).
func newSignalSession(t *testing.T, conference string,
	refresh func(context.Context) (engine.Credentials, error)) (*Session, *fakeTalk) {
	t.Helper()
	ft := newFakeTalk(t, &fakeJitsi{serves: fallbackXMPPDomain})
	sess, err := New(t.Context(), engine.Config{
		URL: fakeTalkHost,
		Extra: map[string]string{
			credentialKeyRoom: conference,
			credentialKeySignal: "wss://" + fakeTalkHost +
				"/jitsi/xmpp-websocket?sessionToken=" + fakeOriginalToken,
		},
		Refresh: refresh,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = sess.Close() })
	s, ok := sess.(*Session)
	if !ok {
		t.Fatal("not a *Session")
	}
	s.httpClient = ft.Client
	return s, ft
}

// Without a Refresh a rejoin joins with the credentials the session has.
// Guard: passes before and after the refresh exists.
func TestWithoutRefreshARejoinUsesTheSameCredentials(t *testing.T) {
	s, ft := newSignalSession(t, fakeConference, nil)
	if err := s.reconnect(t.Context()); err == nil {
		t.Fatal("reconnect succeeded against a server that cannot finish a login")
	}
	want := "sessionToken=" + fakeOriginalToken + "&room=" + fakeConference
	q := ft.Queries()
	if len(q) == 0 {
		t.Fatal("no upgrade")
	}
	for _, got := range q {
		if got != want {
			t.Errorf("query %q, want %q", got, want)
		}
	}
}

func TestARejoinIssuesFreshCredentials(t *testing.T) {
	var is issuer
	s, ft := newSignalSession(t, fakeConference, is.refresh)
	if err := s.reconnect(t.Context()); err == nil {
		t.Fatal("reconnect succeeded against a server that cannot finish a login")
	}
	if is.Calls() != 2 {
		t.Fatalf("refresh ran %d times, want 2", is.Calls())
	}
	want := []string{
		"sessionToken=" + is.token(2) + "&room=" + is.conference(2),
		"sessionToken=" + is.token(3) + "&room=" + is.conference(3),
	}
	got := ft.Queries()
	if len(got) != 2 || got[0] != want[0] || got[1] != want[1] {
		t.Fatalf("queries %q, want %q", got, want)
	}
}

func TestAFullReconnectIssuesFreshCredentials(t *testing.T) {
	var is issuer
	s, ft := newSignalSession(t, fakeConference, is.refresh)
	if err := s.reconnectFull(t.Context()); err == nil {
		t.Fatal("reconnectFull succeeded against a server that cannot finish a login")
	}
	if is.Calls() != 1 {
		t.Fatalf("refresh ran %d times, want 1", is.Calls())
	}
	want := "sessionToken=" + is.token(2) + "&room=" + is.conference(2)
	if got := ft.Queries(); len(got) != 1 || got[0] != want {
		t.Fatalf("queries %q, want [%q]", got, want)
	}
}

func TestARejoinFollowsANewConferenceID(t *testing.T) {
	var is issuer
	s, ft := newSignalSession(t, fakeConference, is.refresh)
	_ = s.reconnectFull(t.Context())
	want := "sessionToken=" + is.token(2) + "&room=" + is.conference(2)
	if got := ft.Queries(); len(got) != 1 || got[0] != want {
		t.Fatalf("queries %q, want [%q]", got, want)
	}
	if is.conference(2) == fakeConference {
		t.Fatal("the new conference must differ from the first")
	}
	_, room, signal := s.target()
	if room != is.conference(2) || !strings.Contains(signal, is.token(2)) {
		t.Fatalf("target room %q signal-has-token %v", room, strings.Contains(signal, is.token(2)))
	}
}

func TestARefreshThatFailsJoinsNothing(t *testing.T) {
	s, ft := newSignalSession(t, fakeConference, func(context.Context) (engine.Credentials, error) {
		return engine.Credentials{}, fmt.Errorf("x: %w", ktalk.ErrUnreachable)
	})
	host0, room0, signal0 := s.target()
	err := s.reconnect(t.Context())
	if !errors.Is(err, ktalk.ErrUnreachable) {
		t.Fatalf("err = %v, want ErrUnreachable", err)
	}
	if q := ft.Queries(); len(q) != 0 {
		t.Fatalf("the fake saw %q", q)
	}
	if h, r, sg := s.target(); h != host0 || r != room0 || sg != signal0 {
		t.Fatal("a failed refresh changed the target")
	}
}

func TestARefreshWithoutARoomIsRefused(t *testing.T) {
	s, ft := newSignalSession(t, fakeConference, func(context.Context) (engine.Credentials, error) {
		return engine.Credentials{URL: fakeTalkHost, Extra: map[string]string{
			credentialKeySignal: "wss://" + fakeTalkHost + "/x?sessionToken=tok-2123456789abcdef",
		}}, nil
	})
	_, room0, signal0 := s.target()
	err := s.refreshCredentials(t.Context())
	if !errors.Is(err, ErrRoomRequired) {
		t.Fatalf("err = %v, want ErrRoomRequired", err)
	}
	if _, r, sg := s.target(); r != room0 || sg != signal0 {
		t.Fatal("a refused refresh was applied")
	}
	if q := ft.Queries(); len(q) != 0 {
		t.Fatalf("the fake saw %q", q)
	}
}

func TestARefreshedSignalURLGoesThroughTheSameCheck(t *testing.T) {
	const evil = "wss://acme.ktalk.ru/x?a=b';config.hosts.domain='evil"
	s, _ := newSignalSession(t, fakeConference, func(context.Context) (engine.Credentials, error) {
		return engine.Credentials{URL: "other.ktalk.ru", Extra: map[string]string{
			credentialKeyRoom: "zzzzzzzzzzzz", credentialKeySignal: evil,
		}}, nil
	})
	host0, room0, signal0 := s.target()
	err := s.refreshCredentials(t.Context())
	if !errors.Is(err, ErrSignalURL) {
		t.Fatalf("err = %v, want ErrSignalURL", err)
	}
	for _, leak := range []string{evil, "evil", "acme", "tok-", "zzzz", "other"} {
		if strings.Contains(err.Error(), leak) {
			t.Errorf("the error %q echoes %q", err, leak)
		}
	}
	if h, r, sg := s.target(); h != host0 || r != room0 || sg != signal0 {
		t.Fatal("a refused signalling URL was applied")
	}
}

// The service ending the conference closes the bridge; the rejoin that
// follows must issue credentials before it joins.
func TestTheServiceEndingTheConferenceIssuesBeforeTheRejoin(t *testing.T) {
	var is issuer
	s, ft := newSignalSession(t, fakeConference, is.refresh)
	s.SetShouldReconnect(func() bool { return true })
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	go s.WatchConnection(ctx)

	s.deliverBridgeMessage(j.BridgeMessage{}, false)

	deadline := time.Now().Add(2 * time.Second)
	for len(ft.Queries()) == 0 && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	q := ft.Queries()
	if len(q) == 0 {
		t.Fatal("no rejoin within 2 s")
	}
	if want := "sessionToken=" + is.token(2) + "&room=" + is.conference(2); q[0] != want {
		t.Errorf("first query %q, want %q", q[0], want)
	}
	for _, got := range q {
		if strings.Contains(got, fakeOriginalToken) {
			t.Errorf("a query carries the original token: %q", got)
		}
	}
}

// F4: a refresh never changes whether the session has a signalling URL, in
// either direction, and a refused one changes nothing.
func TestARefreshCannotAddOrDropTheSignallingURL(t *testing.T) {
	withSignal := func(context.Context) (engine.Credentials, error) {
		return engine.Credentials{URL: "other.ktalk.ru", Extra: map[string]string{
			credentialKeyRoom:   "zzzzzzzzzzzz",
			credentialKeySignal: "wss://other.ktalk.ru/x?sessionToken=tok-2123456789abcdef",
		}}, nil
	}
	withoutSignal := func(context.Context) (engine.Credentials, error) {
		return engine.Credentials{URL: "other.ktalk.ru", Extra: map[string]string{
			credentialKeyRoom: "zzzzzzzzzzzz",
		}}, nil
	}
	plain, err := New(t.Context(), engine.Config{
		URL:     testHost,
		Extra:   map[string]string{credentialKeyRoom: testRoom},
		OnData:  func([]byte) {},
		Refresh: withSignal,
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = plain.Close() })
	talk, _ := newSignalSession(t, fakeConference, withoutSignal)
	plainSession, ok := plain.(*Session)
	if !ok {
		t.Fatal("not a *Session")
	}
	for name, s := range map[string]*Session{"plain gains one": plainSession, "talk loses it": talk} {
		t.Run(name, func(t *testing.T) {
			host0, room0, signal0 := s.target()
			err := s.refreshCredentials(t.Context())
			if !errors.Is(err, ErrSignalURL) {
				t.Fatalf("err = %v, want ErrSignalURL", err)
			}
			for _, leak := range []string{"other", "zzzz", "tok-"} {
				if strings.Contains(err.Error(), leak) {
					t.Errorf("the error %q echoes %q", err, leak)
				}
			}
			if h, r, sg := s.target(); h != host0 || r != room0 || sg != signal0 {
				t.Fatal("a refused refresh changed the session's host, room or signalling URL")
			}
		})
	}
}
