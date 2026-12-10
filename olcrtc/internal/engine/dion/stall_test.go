package dion

import (
	"log"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pion/rtp"
)

// pump writes VP8 packets into the fake's relay track every 20 ms while on is
// set, until the test ends.
func pump(t *testing.T, f *fakeDion, on *atomic.Bool) {
	t.Helper()
	stop := make(chan struct{})
	t.Cleanup(func() { close(stop) })
	var seq atomic.Uint32
	go func() {
		for {
			select {
			case <-stop:
				return
			case <-time.After(20 * time.Millisecond):
			}
			if !on.Load() {
				continue
			}
			n := seq.Add(1)
			_ = f.relay.WriteRTP(&rtp.Packet{
				Header:  rtp.Header{Version: 2, PayloadType: 96, SequenceNumber: uint16(n), Timestamp: n * 1800}, //nolint:gosec // wraps
				Payload: []byte{0x10, 0x02, 0x00, 0x9d, 0x01, 0x2a, 0x40, 0x01},
			})
		}
	}()
}

// A live server whose video pauses past stallAfter is marked stale; once its
// video arrives again the mark goes and the sharer is subscribed again.
func TestClientRestoresASharerWhoseVideoResumes(t *testing.T) {
	fast(t)
	old := stallAfter
	stallAfter = 300 * time.Millisecond
	t.Cleanup(func() { stallAfter = old })
	f := newFakeDion(t)
	f.relayMid = "14"
	f.speakers = sharerSpeakers("s-live")
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "subscription", func() bool { return f.count(methodGetScreen) == 1 })
	var on atomic.Bool
	on.Store(true)
	pump(t, f, &on)
	time.Sleep(time.Second)
	on.Store(false)
	within(t, 5*time.Second, "the stall noticed", func() bool {
		_, sh, ok := peekGen(s)
		return sh == "" && !ok
	})
	on.Store(true)
	within(t, 5*time.Second, "the live sharer restored", func() bool {
		_, sh, ok := peekGen(s)
		return sh == "s-live" && ok
	})
}

// A mark expires after staleExpiry, so a sharer is asked for again even if no
// video came.
func TestStaleMarkExpires(t *testing.T) {
	fast(t)
	oldStall, oldExp := stallAfter, staleExpiry
	stallAfter, staleExpiry = 300*time.Millisecond, 1500*time.Millisecond
	t.Cleanup(func() { stallAfter, staleExpiry = oldStall, oldExp })
	f := newFakeDion(t)
	f.speakers = sharerSpeakers("s-ghost")
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "subscription", func() bool { return f.count(methodGetScreen) == 1 })
	within(t, 5*time.Second, "the ghost dropped", func() bool {
		_, sh, ok := peekGen(s)
		return sh == "" && !ok
	})
	within(t, 10*time.Second, "the ghost asked for again after the mark expired",
		func() bool { return f.count(methodGetScreen) >= 2 })
}

// Only the screen share's own stream proves the sharer is alive: video on any
// other slot must not hide a stalled sharer.
func TestOtherVideoDoesNotHideAStalledSharer(t *testing.T) {
	fast(t)
	old := stallAfter
	stallAfter = 300 * time.Millisecond
	t.Cleanup(func() { stallAfter = old })
	f := newFakeDion(t)
	f.relayMid = "16"
	f.speakers = sharerSpeakers("s-ghost")
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "subscription", func() bool { return f.count(methodGetScreen) == 1 })
	var on atomic.Bool
	on.Store(true)
	pump(t, f, &on)
	within(t, 5*time.Second, "the ghost dropped while another slot carries video", func() bool {
		_, sh, ok := peekGen(s)
		return sh == "" && !ok
	})
}

// guestCount is how many guests the join's server side knows.
func guestCount(s *Session) int {
	s.mu.Lock()
	g := s.gen
	s.mu.Unlock()
	if g == nil {
		return -1
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	return len(g.guests)
}

// A speakers answer composed before a guest left must not bring it back.
func TestLateSpeakersAnswerDoesNotResurrectAGuest(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = func(me string) map[string]any {
		return map[string]any{
			"speakers":      []map[string]any{{"session_id": "s-a", "user_id": "u-s-a", "name": "n-s-a", "cam_state": true}},
			"screensharing": map[string]any{"session_id": me},
		}
	}
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "the listed guest subscribed", func() bool { return f.count(methodGetVideo) == 1 })
	f.send(methodSpeakerLeft, map[string]any{"session_id": "s-a"})
	within(t, 5*time.Second, "the guest dropped", func() bool { return guestCount(s) == 0 })
	// The fake keeps naming it; further answers arrive on the stats ticker.
	asked := f.count(methodSpeakersState)
	within(t, 5*time.Second, "another speakers state", func() bool { return f.count(methodSpeakersState) > asked })
	time.Sleep(300 * time.Millisecond)
	if n, got := f.count(methodGetVideo), guestCount(s); n != 1 || got != 0 {
		t.Fatalf("a guest that left came back: %d subscriptions, %d guests", n, got)
	}
}

// A guest the call's own list does not name is gone, even if its leave was
// never heard.
func TestSpeakersAnswerDropsUnlistedGuests(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = func(me string) map[string]any {
		return map[string]any{"speakers": []any{}, "screensharing": map[string]any{"session_id": me}}
	}
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "the first answer", func() bool { return f.count(methodSpeakersState) >= 1 })
	time.Sleep(200 * time.Millisecond)
	f.joined("s-a", true)
	within(t, 5*time.Second, "the guest subscribed", func() bool { return f.count(methodGetVideo) >= 1 })
	within(t, 5*time.Second, "the unlisted guest dropped", func() bool { return guestCount(s) == 0 })
}

func listedGuest(cam bool) func(string) map[string]any {
	return func(me string) map[string]any {
		return map[string]any{
			"speakers":      []map[string]any{{"session_id": "s-a", "user_id": "u-s-a", "name": "n-s-a", "cam_state": cam}},
			"screensharing": map[string]any{"session_id": me},
		}
	}
}

func guestHasSlot(s *Session) bool {
	s.mu.Lock()
	g := s.gen
	s.mu.Unlock()
	if g == nil {
		return false
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	_, ok := g.slotOf["s-a"]
	return ok && g.camOK["s-a"]
}

// The cap stops the fast retries only: the speakers poll still asks again for
// a listed guest without a slot, so a phone slow to come up gets its camera.
func TestSpeakersPollAsksAgainPastTheRetryCap(t *testing.T) {
	fast(t)
	statEvery = 600 * time.Millisecond
	f := newFakeDion(t)
	f.videoBare = maxSlotRetries + 1
	f.speakers = listedGuest(false)
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "the cap reached", func() bool { return f.count(methodGetVideo) > maxSlotRetries })
	within(t, 5*time.Second, "the poll asked again and the guest got its slot", func() bool { return guestHasSlot(s) })
}

// An answer that lists the guest with its camera on resets the count, so the
// fast retries resume.
func TestCameraOnAnswerResumesTheFastRetries(t *testing.T) {
	fast(t)
	statEvery = 600 * time.Millisecond
	f := newFakeDion(t)
	f.videoBare = 1000
	f.speakers = listedGuest(false)
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "the cap reached", func() bool { return f.count(methodGetVideo) > maxSlotRetries })
	f.mu.Lock()
	f.speakers = listedGuest(true)
	f.mu.Unlock()
	base := f.count(methodGetVideo)
	// Without a reset a poll adds one ask; with it the retries add several.
	within(t, 5*time.Second, "the fast retries resumed", func() bool { return f.count(methodGetVideo) >= base+maxSlotRetries })
}

// The first time a confirmed server has to switch its screen share on again
// is logged at Info, so a soak shows whether DION ever drops the sharer.
func TestDroppedScreenShareIsLoggedOnce(t *testing.T) {
	fast(t)
	var buf lockedBuffer
	old := log.Writer()
	log.SetOutput(&buf)
	t.Cleanup(func() { log.SetOutput(old) })
	f := newFakeDion(t)
	f.speakers = func(me string) map[string]any {
		return map[string]any{"speakers": []any{}, "screensharing": map[string]any{"session_id": me}}
	}
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "confirmed", func() bool {
		s.mu.Lock()
		g := s.gen
		s.mu.Unlock()
		if g == nil {
			return false
		}
		g.mu.Lock()
		defer g.mu.Unlock()
		return g.screenSharing
	})
	f.mu.Lock()
	f.speakers = ghostSharer
	f.mu.Unlock()
	within(t, 5*time.Second, "switch_on repeated", func() bool { return f.count(methodScreenOn) >= 4 })
	if n := strings.Count(buf.String(), "screen share dropped"); n != 1 {
		t.Fatalf("%d log lines about a dropped screen share, want 1", n)
	}
}
