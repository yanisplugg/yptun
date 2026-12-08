package jitsi

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/pion/webrtc/v4"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

// ai-generated: whole file (Kontur Talk engine, final fix wave F2 and F3).

// installedPC puts a real, unconnected peer connection in the session as a
// negotiation would, and returns it to observe. A connection that is not
// closed by the time the test looks is a connection left open.
func installedPC(t *testing.T, s *Session) *webrtc.PeerConnection {
	t.Helper()
	pc, err := webrtc.NewPeerConnection(webrtc.Configuration{})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = pc.Close() })
	s.installPeerConnectionState(pc, s.newAttempt())
	return pc
}

func pcClosed(pc *webrtc.PeerConnection) bool {
	return pc.ConnectionState() == webrtc.PeerConnectionStateClosed
}

// F2: reinitiateBridge hands every failure to reconnectFull, and a reinitiate
// has negotiated a connection by then. The reinitiate itself needs a live
// library session, so the test stands the failed reinitiate's connection in
// the session and calls reconnectFull, as reinitiateBridge does; the refresh
// that fails ends it before anything is joined.
func TestAFullReconnectClosesThePeerConnectionItReplaces(t *testing.T) {
	s, _ := newSignalSession(t, fakeConference, func(context.Context) (engine.Credentials, error) {
		return engine.Credentials{}, errors.New("no credentials")
	})
	pc := installedPC(t, s)
	if err := s.reconnectFull(t.Context()); err == nil {
		t.Fatal("reconnectFull succeeded without credentials")
	}
	if !pcClosed(pc) {
		t.Fatalf("the replaced peer connection is %s, want closed", pc.ConnectionState())
	}
	s.teardownPC() // with no connection: a no-op
}

func TestAFullReconnectOfAClosedSessionAsksForNothing(t *testing.T) {
	var is issuer
	s, ft := newSignalSession(t, fakeConference, is.refresh)
	ft.AcceptJoin()
	_ = s.Close()
	if err := s.reconnectFull(t.Context()); !errors.Is(err, ErrSessionClosed) {
		t.Fatalf("err = %v, want ErrSessionClosed", err)
	}
	if is.Calls() != 0 {
		t.Fatalf("credentials asked %d times for a closed session", is.Calls())
	}
	if q := ft.Queries(); len(q) != 0 {
		t.Fatalf("a closed session joined: %q", q)
	}
}

func TestAFullReconnectClosedDuringTheRefreshDoesNotJoin(t *testing.T) {
	var is issuer
	var s *Session
	var ft *fakeTalk
	s, ft = newSignalSession(t, fakeConference, func(ctx context.Context) (engine.Credentials, error) {
		_ = s.Close()
		return is.refresh(ctx)
	})
	ft.AcceptJoin()
	if err := s.reconnectFull(t.Context()); !errors.Is(err, ErrSessionClosed) {
		t.Fatalf("err = %v, want ErrSessionClosed", err)
	}
	if q := ft.Queries(); len(q) != 0 {
		t.Fatalf("joined after Close: %q", q)
	}
}

func TestARejoinClosedDuringTheRefreshDoesNotJoin(t *testing.T) {
	var is issuer
	var s *Session
	var ft *fakeTalk
	s, ft = newSignalSession(t, fakeConference, func(ctx context.Context) (engine.Credentials, error) {
		_ = s.Close()
		return is.refresh(ctx)
	})
	ft.AcceptJoin()
	if err := s.reconnect(t.Context()); !errors.Is(err, ErrSessionClosed) {
		t.Fatalf("err = %v, want ErrSessionClosed", err)
	}
	if q := ft.Queries(); len(q) != 0 {
		t.Fatalf("joined after Close: %q", q)
	}
}

// F3 (3): a Close that lands while the setup runs leaves no connection. The
// connection a setup makes after Close has already run is stood in by one
// installed once the session is closed; the wait for the server's jingle is
// ended by the caller's context.
func TestAFullReconnectClosedDuringTheSetupLeavesNoPeerConnection(t *testing.T) {
	s, ft := newSignalSession(t, fakeConference, nil)
	ft.AcceptJoin()
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	pcs := make(chan *webrtc.PeerConnection, 1)
	go func() {
		for ft.Joined() == 0 { // the room is joined; the wait for jingle begins
			time.Sleep(2 * time.Millisecond)
		}
		time.Sleep(100 * time.Millisecond) // the join call returns and the wait starts
		_ = s.Close()
		pcs <- installedPC(t, s)
		cancel()
	}()
	if err := s.reconnectFull(ctx); !errors.Is(err, ErrSessionClosed) {
		t.Fatalf("err = %v, want ErrSessionClosed", err)
	}
	select {
	case pc := <-pcs:
		if !pcClosed(pc) {
			t.Fatalf("a connection outlived Close: %s", pc.ConnectionState())
		}
	case <-time.After(5 * time.Second):
		t.Fatal("the test's Close never ran")
	}
}
