package dion

import (
	"context"
	"errors"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pion/webrtc/v4"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

// A join that ends while the rejoin's reconnect callback still runs must be
// rejoined: the callback holds the session in "reconnecting" for a while.
func TestJoinLostDuringTheReconnectCallbackIsRejoined(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(true))
	var notified atomic.Int32
	s.SetReconnectCallback(func() {
		if notified.Add(1) == 1 {
			f.send(methodYouKicked, nil)
			time.Sleep(300 * time.Millisecond) // the upper layer's handler takes a moment
		}
	})
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)
	s.Reconnect("test")
	within(t, 15*time.Second, "a second rejoin after the new join was kicked", func() bool { return notified.Load() >= 2 })
}

// DION also ends a call by closing the media on both ends with no you_kicked;
// the engine rejoins on the peer connection closing.
func TestMediaClosedByTheCallRejoins(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(true))
	var notified atomic.Int32
	s.SetReconnectCallback(func() { notified.Add(1) })
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)
	within(t, 10*time.Second, "DTLS up", s.CanSend)
	f.mu.Lock()
	pc := f.pcs[len(f.pcs)-1]
	f.mu.Unlock()
	// Both ends' DTLS up: a close before the fake's own handshake ended sends
	// no close_notify.
	within(t, 10*time.Second, "the fake's side connected", func() bool {
		return pc.ConnectionState() == webrtc.PeerConnectionStateConnected
	})
	_ = pc.Close()
	// The close_notify is one UDP datagram: normally the rejoin follows in under
	// a second, and if it is lost ICE fails after about 30 s and it follows then.
	within(t, 50*time.Second, "a rejoin after the media closed", func() bool { return notified.Load() == 1 })
	if f.wssCount() != 2 {
		t.Fatalf("%d joins, want 2", f.wssCount())
	}
}

// A call DION ends about every 90 minutes is rejoined each time; only failed
// attempts count towards ending the session, never the successful rejoins.
func TestSuccessfulRejoinsNeverEndTheSession(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(false))
	var notified, ended atomic.Int32
	s.SetReconnectCallback(func() { notified.Add(1) })
	s.SetEndedCallback(func(string) { ended.Add(1) })
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)
	for i := int32(1); i <= maxReconnects+2; i++ {
		s.Reconnect("test")
		within(t, 20*time.Second, "the rejoin", func() bool { return notified.Load() == i })
	}
	if ended.Load() != 0 {
		t.Fatalf("the session ended after %d successful rejoins", notified.Load())
	}
}

// A config without the call's event id fails at once, not after the join wait.
func TestNewRefusesAConfigWithoutAnEventID(t *testing.T) {
	cfg := engine.Config{URL: "https://dion.vc/event/" + testSlug, Token: "tok1", Extra: map[string]string{"slug": testSlug}}
	if _, err := New(context.Background(), cfg); !errors.Is(err, ErrNoEventID) {
		t.Fatalf("err = %v, want ErrNoEventID", err)
	}
	cfg.Extra = nil
	if _, err := New(context.Background(), cfg); !errors.Is(err, ErrNoEventID) {
		t.Fatalf("nil extra: err = %v", err)
	}
}

// A server that is closed (the exit's olcrtc restarting) tells the call it
// stops sharing, so no ghost keeps the screen share until DION times it out.
func TestServerCloseLeavesTheScreenShare(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	_ = s.Close()
	within(t, 3*time.Second, "screensharing_switch_off", func() bool { return f.count(methodScreenOff) == 1 })
}

// A client has no screen share to leave.
func TestClientCloseSendsNoSwitchOff(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	c, _ := newSession(t, f.config(false))
	connect(t, c)
	_ = c.Close()
	time.Sleep(200 * time.Millisecond)
	if n := f.count(methodScreenOff); n != 0 {
		t.Fatalf("a client sent %d switch_off", n)
	}
}
