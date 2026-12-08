package jitsi

import (
	"context"
	"slices"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

// ai-generated: whole file (Kontur Talk engine, Task 8).

const (
	presenceServer  = "srv00001"
	presenceClient  = "cli00002"
	presenceLeaveOf = "jitsi reconnect requested: the peer left the room"
)

// presenceRoom is a settable occupant list that counts the polls it answers,
// so a test waits for polls instead of sleeping.
type presenceRoom struct {
	list    atomic.Pointer[[]string]
	flap    atomic.Int32 // answers still to serve without the server
	answers atomic.Int64 // polls answered
	missing atomic.Int64 // polls answered without the server
}

func (r *presenceRoom) set(names ...string) { r.list.Store(&names) }

func (r *presenceRoom) occupants() []string {
	r.answers.Add(1)
	var names []string
	if l := r.list.Load(); l != nil {
		names = append(names, (*l)...)
	}
	if r.flap.Load() > 0 {
		r.flap.Add(-1)
		names = []string{presenceClient}
	}
	if !slices.Contains(names, presenceServer) {
		r.missing.Add(1)
	}
	return names
}

// polls waits for n more answers than the room has given so far.
func (r *presenceRoom) polls(t *testing.T, n int64) {
	t.Helper()
	want := r.answers.Load() + n
	presenceWithin(t, 10*time.Second, "polls answered", func() bool { return r.answers.Load() >= want })
}

// presenceLong is the wait for something that must happen; it returns as soon
// as it does.
const presenceLong = 5 * time.Second

func latch(s *Session, name string) {
	if name == "" {
		s.peerEndpoint.Store(nil)
		return
	}
	s.peerEndpoint.Store(&name)
}

// watchedClient is a single-peer session with the watch's inputs set and the
// watch running, as Connect launches it.
func watchedClient(t *testing.T, r *presenceRoom, latched string, every time.Duration) *Session {
	t.Helper()
	js := newSilentSession(t)
	js.SetShouldReconnect(func() bool { return true })
	js.bridgeReady.Store(true)
	js.presenceEvery = every
	js.occupants = r.occupants
	latch(js, latched)
	js.goLaunch(js.watchPeerPresence)
	return js
}

func presenceWithin(t *testing.T, within time.Duration, what string, ok func() bool) {
	t.Helper()
	deadline := time.Now().Add(within)
	for time.Now().Before(deadline) {
		if ok() {
			return
		}
		time.Sleep(2 * time.Millisecond)
	}
	t.Fatalf("not within %s: %s", within, what)
}

const presenceTick = 10 * time.Millisecond

func TestAClientRejoinsWhenItsServerLeavesTheRoom(t *testing.T) {
	buf := captureLogs(t)
	r := &presenceRoom{}
	r.set(presenceServer, presenceClient)
	js := watchedClient(t, r, presenceServer, presenceTick)
	r.polls(t, 5)
	if reconnectQueued(js) {
		t.Fatal("a reconnect was queued while the server was in the room")
	}
	r.set(presenceClient)
	presenceWithin(t, presenceLong, "a reconnect queued", func() bool { return reconnectQueued(js) })
	if !strings.Contains(buf.String(), presenceLeaveOf) {
		t.Fatalf("log lacks %q:\n%s", presenceLeaveOf, buf.String())
	}
}

func TestAPresenceFlapIsNotALeave(t *testing.T) {
	r := &presenceRoom{}
	r.set(presenceServer, presenceClient)
	js := watchedClient(t, r, presenceServer, presenceTick)
	r.polls(t, 2)
	r.flap.Store(1) // exactly one poll without the server
	presenceWithin(t, presenceLong, "the absent poll served", func() bool { return r.missing.Load() == 1 })
	r.polls(t, 5)
	if got := r.missing.Load(); got != 1 {
		t.Fatalf("absent answers %d, want exactly 1", got)
	}
	if reconnectQueued(js) {
		t.Fatal("one absent poll was taken for a leave")
	}
}

func TestAnotherOccupantLeavingIsNotTheServer(t *testing.T) {
	r := &presenceRoom{}
	r.set(presenceServer, presenceClient)
	js := watchedClient(t, r, presenceServer, presenceTick)
	r.polls(t, 2)
	r.set(presenceServer)
	r.polls(t, 5) // two absent polls in a row could have happened by now
	if r.missing.Load() != 0 {
		t.Fatal("the server was reported missing")
	}
	if reconnectQueued(js) {
		t.Fatal("another occupant leaving was taken for the server")
	}
}

// With no latch the watch does not read the room (serverMissing answers
// before it asks), so no poll can be counted. That it runs is shown the other
// way: latching afterwards, with the server absent, makes it fire.
func TestNoLatchedPeerNoRejoin(t *testing.T) {
	r := &presenceRoom{}
	js := watchedClient(t, r, "", presenceTick)
	time.Sleep(10 * presenceTick) // nothing may fire; the fire below proves the watch was alive
	if reconnectQueued(js) {
		t.Fatal("a session with no latched server rejoined")
	}
	if r.answers.Load() != 0 {
		t.Fatal("the watch read the room with nothing latched")
	}
	r.set(presenceServer, presenceClient)
	latch(js, presenceServer)
	r.polls(t, 2) // the latch is named by the list
	r.set(presenceClient)
	presenceWithin(t, presenceLong, "the watch fired once latched", func() bool { return reconnectQueued(js) })
}

// One leave asks once (the latch is cleared), and the count starts from zero
// for the next latch: a single absent poll is no leave, two in a row are.
func TestTheWatchFiresOncePerLeave(t *testing.T) {
	const every = 100 * time.Millisecond // the test latches again within a tick
	r := &presenceRoom{}
	r.set(presenceServer, presenceClient)
	js := watchedClient(t, r, presenceServer, every)
	r.polls(t, 2)
	r.set(presenceClient)
	presenceWithin(t, presenceLong, "the first reconnect", func() bool { return reconnectQueued(js) })
	if js.peerEndpoint.Load() != nil {
		t.Fatal("the latch was not cleared at the leave")
	}
	if got := r.missing.Load(); got != presenceGoneAfter {
		t.Fatalf("the leave took %d absent polls, want %d", got, presenceGoneAfter)
	}
	// The request marks the bridge down just after it queues.
	presenceWithin(t, presenceLong, "the bridge marked down", func() bool { return !js.bridgeReady.Load() })
	js.bridgeReady.Store(true)

	// The next latch: one absent poll, then present, is no fire.
	r.set(presenceServer, presenceClient)
	r.flap.Store(1)
	latch(js, presenceServer)
	presenceWithin(t, presenceLong, "the absent poll served", func() bool { return r.missing.Load() == presenceGoneAfter+1 })
	// Three polls past the absent one, or a fire, whichever comes first.
	want := r.answers.Load() + 3
	fired := false
	presenceWithin(t, 10*time.Second, "three polls or a fire", func() bool {
		fired = reconnectQueued(js)
		return fired || r.answers.Load() >= want
	})
	if fired {
		t.Fatal("one absent poll after a leave fired: the count was not started over")
	}
	if js.peerEndpoint.Load() == nil {
		t.Fatal("the latch was cleared without a leave")
	}
	// Two absent polls in a row fire again.
	r.set(presenceClient)
	presenceWithin(t, presenceLong, "the second reconnect", func() bool { return reconnectQueued(js) })
	if got := r.missing.Load(); got != 2*presenceGoneAfter+1 {
		t.Fatalf("absent answers %d at the second fire, want %d", got, 2*presenceGoneAfter+1)
	}
}

func TestAServerDoesNotWatchPresence(t *testing.T) {
	buf := captureLogs(t)
	sess, err := New(context.Background(), engine.Config{
		URL:        testHost,
		Extra:      map[string]string{credentialKeyRoom: testRoom},
		OnPeerData: func(string, []byte) {},
	})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = sess.Close() })
	js := sess.(*Session)
	js.SetShouldReconnect(func() bool { return true })
	js.bridgeReady.Store(true)
	js.presenceEvery = 10 * time.Millisecond
	js.occupants = func() []string { return nil }
	latch(js, presenceServer)
	returned := make(chan struct{})
	go func() { js.watchPeerPresence(); close(returned) }()
	select {
	case <-returned:
	case <-time.After(100 * time.Millisecond):
		t.Fatal("a server's watch kept running")
	}
	time.Sleep(50 * time.Millisecond)
	if reconnectQueued(js) || strings.Contains(buf.String(), presenceLeaveOf) {
		t.Fatal("a server asked for a reconnect")
	}
}

func TestConnectStartsThePresenceWatch(t *testing.T) {
	buf := captureLogs(t)
	s, ft := newSignalSession(t, fakeConference, nil)
	ft.AcceptJoin()
	r := &presenceRoom{}
	r.set(presenceServer)
	s.presenceEvery = 10 * time.Millisecond
	s.occupants = r.occupants
	s.SetShouldReconnect(func() bool { return true })
	if err := s.Connect(t.Context()); err != nil {
		t.Fatalf("Connect: %v", err)
	}
	s.bridgeReady.Store(true)
	latch(s, presenceServer)
	r.polls(t, 5)
	if reconnectQueued(s) {
		t.Fatal("a reconnect was queued while the server was in the room")
	}
	r.set()
	presenceWithin(t, presenceLong, "a reconnect queued", func() bool { return reconnectQueued(s) })
	if !strings.Contains(buf.String(), presenceLeaveOf) {
		t.Fatalf("log lacks %q:\n%s", presenceLeaveOf, buf.String())
	}
}

// What a leave seen while a reconnect is under way does. Documents the
// outcome: the request is dropped by requestReconnect, the latch is already
// cleared, and nothing else asks. The reconnect under way ends in
// finishReconnect, which clears the latch itself and waits for a server like
// any client does.
func TestALeaveDuringAReconnectIsDroppedAndLeavesTheClientWaiting(t *testing.T) {
	buf := captureLogs(t)
	r := &presenceRoom{}
	r.set(presenceServer, presenceClient)
	js := newSilentSession(t)
	js.SetShouldReconnect(func() bool { return true })
	js.reconnecting.Store(true)
	js.bridgeReady.Store(true)
	js.presenceEvery = 10 * time.Millisecond
	js.occupants = r.occupants
	latch(js, presenceServer)
	js.goLaunch(js.watchPeerPresence)
	r.polls(t, 2) // the server is named, then it leaves
	r.set(presenceClient)
	presenceWithin(t, presenceLong, "the latch cleared", func() bool { return js.peerEndpoint.Load() == nil })
	time.Sleep(50 * time.Millisecond)
	if reconnectQueued(js) {
		t.Fatal("a reconnect was queued during a reconnect")
	}
	if strings.Contains(buf.String(), presenceLeaveOf) {
		t.Fatal("the dropped request was logged as made")
	}
	if !js.bridgeReady.Load() {
		t.Fatal("the bridge was marked down by a dropped request")
	}
}

// F1: an absence counts only once the latched endpoint has been seen in the
// list since it was latched.

func TestAListThatNeverNamesTheServerIsNeverALeave(t *testing.T) {
	for name, names := range map[string][]string{
		"empty":           nil,
		"other endpoints": {presenceClient, "cli00001"},
	} {
		t.Run(name, func(t *testing.T) {
			r := &presenceRoom{}
			r.set(names...)
			js := watchedClient(t, r, presenceServer, presenceTick)
			r.polls(t, 4*presenceGoneAfter)
			if reconnectQueued(js) {
				t.Fatal("a reconnect was asked for a server the list never named")
			}
			if js.peerEndpoint.Load() == nil {
				t.Fatal("the latch was cleared for a server the list never named")
			}
		})
	}
}

func TestASeenServerThatLeavesAsksExactlyOnce(t *testing.T) {
	r := &presenceRoom{}
	r.set(presenceServer, presenceClient)
	js := watchedClient(t, r, presenceServer, presenceTick)
	r.polls(t, 2)
	r.set(presenceClient)
	presenceWithin(t, presenceLong, "a reconnect queued", func() bool { return reconnectQueued(js) })
	// The latch is cleared with the request, so the watch reads nothing more
	// and cannot ask again: the count of absent polls stays where it stopped.
	if got := r.missing.Load(); got != presenceGoneAfter {
		t.Fatalf("the leave took %d absent polls, want %d", got, presenceGoneAfter)
	}
	if reconnectQueued(js) {
		t.Fatal("one leave asked more than once")
	}
	if js.peerEndpoint.Load() != nil {
		t.Fatal("the latch was not cleared at the leave")
	}
}

func TestANewLatchMustBeSeenBeforeItsAbsenceCounts(t *testing.T) {
	const next = "srv00002"
	r := &presenceRoom{}
	r.set(presenceServer, presenceClient)
	js := watchedClient(t, r, presenceServer, presenceTick)
	r.polls(t, 2) // the first server is seen
	latch(js, next)
	r.polls(t, 4*presenceGoneAfter) // the list does not name it yet
	if reconnectQueued(js) {
		t.Fatal("an unseen new latch's absence counted")
	}
	r.set(presenceServer, next, presenceClient)
	r.polls(t, 3)
	r.set(presenceServer, presenceClient)
	presenceWithin(t, presenceLong, "a reconnect after the new latch was seen and left", func() bool { return reconnectQueued(js) })
}

func TestTheSameEndpointLatchedAgainStartsUnseen(t *testing.T) {
	r := &presenceRoom{}
	r.set(presenceServer, presenceClient)
	js := watchedClient(t, r, presenceServer, presenceTick)
	r.polls(t, 2)
	r.set(presenceClient)
	presenceWithin(t, presenceLong, "the first reconnect", func() bool { return reconnectQueued(js) })
	presenceWithin(t, presenceLong, "the bridge marked down", func() bool { return !js.bridgeReady.Load() })
	js.bridgeReady.Store(true)
	latch(js, presenceServer) // the same name, a new latch, still absent
	r.polls(t, 4*presenceGoneAfter)
	if reconnectQueued(js) {
		t.Fatal("a second reconnect was asked from an empty list")
	}
}
