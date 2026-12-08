package jitsi

import (
	"context"
	"errors"
	"fmt"
	"os"
	"slices"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pion/webrtc/v4"
	"github.com/zarazaex69/j"
)

// ai-generated: whole file (Kontur Talk engine, Task 7).

func TestTURNRotationOffersOneHostAtATime(t *testing.T) {
	var r turnRotation
	got := urlsOf(offerURLs(&r, turnServers()))
	want := []string{"stun:s1:3478", "turn:h1:443?transport=udp", "turns:h1:443?transport=tcp"}
	if !slices.Equal(got, want) {
		t.Fatalf("offer %v, want %v", got, want)
	}
}

func TestTURNRotationSkipsTheHostThatFailed(t *testing.T) {
	var r turnRotation
	_, host := r.offer(turnServers())
	if host != "h1" {
		t.Fatalf("offered host %q, want h1", host)
	}
	skipped, of := r.fail(host)
	if skipped != 1 || of != 2 {
		t.Fatalf("fail() = (%d, %d), want (1, 2)", skipped, of)
	}
	if got := r.skippedHosts(); !slices.Equal(got, []string{"h1"}) {
		t.Fatalf("skipped %v, want [h1]", got)
	}
	got := urlsOf(offerURLs(&r, turnServers()))
	want := []string{"stun:s1:3478", "turns:h2:443?transport=tcp"}
	if !slices.Equal(got, want) {
		t.Fatalf("next offer %v, want %v", got, want)
	}
}

func TestTURNRotationStartsOverWhenEveryHostFailed(t *testing.T) {
	var r turnRotation
	_, h := r.offer(turnServers())
	r.fail(h)
	_, h = r.offer(turnServers())
	r.fail(h)
	got := urlsOf(offerURLs(&r, turnServers()))
	if !slices.Contains(got, "turns:h1:443?transport=tcp") || slices.Contains(got, "turns:h2:443?transport=tcp") {
		t.Fatalf("offer %v, want h1 again", got)
	}
	if s := r.skippedHosts(); len(s) != 0 {
		t.Fatalf("skipped %v after starting over, want none", s)
	}
}

func TestTURNRotationWithoutTURNKeepsEverything(t *testing.T) {
	var r turnRotation
	in := []webrtc.ICEServer{{URLs: []string{"stun:s1:3478"}}, {URLs: []string{"stun:s2:3478"}}}
	if got := urlsOf(offerURLs(&r, in)); !slices.Equal(got, []string{"stun:s1:3478", "stun:s2:3478"}) {
		t.Fatalf("offer %v", got)
	}
	if _, host := r.offer(in); host != "" {
		t.Fatalf("offered host %q for a STUN-only list", host)
	}
	if skipped, of := r.fail(""); skipped != 0 || of != 0 {
		t.Fatalf("fail(\"\") = (%d, %d) with nothing offered, want (0, 0)", skipped, of)
	}
	if len(r.skippedHosts()) != 0 {
		t.Fatalf("recorded something: %v", r.skippedHosts())
	}
}

// A fresh set of servers may name hosts never seen and drop a skipped one.
func TestTURNRotationFollowsAFreshSetOfServers(t *testing.T) {
	var r turnRotation
	_, h := r.offer(turnServers())
	r.fail(h) // h1 skipped
	fresh := []webrtc.ICEServer{{URLs: []string{"turns:h3:443?transport=tcp"}, Username: "u", Credential: "c"}}
	if got := urlsOf(offerURLs(&r, fresh)); !slices.Equal(got, []string{"turns:h3:443?transport=tcp"}) {
		t.Fatalf("offer %v, want h3", got)
	}
	if s := r.skippedHosts(); !slices.Equal(s, []string{"h1"}) {
		t.Fatalf("a host no longer named was forgotten: %v", s)
	}
}

// A skipped host stays skipped when a later list leaves it out, and is still
// skipped when a list names it again.
func TestTURNRotationKeepsASkippedHostThatLeftTheList(t *testing.T) {
	var r turnRotation
	_, h := r.offer(turnServers()) // h1
	r.fail(h)
	later := []webrtc.ICEServer{
		{URLs: []string{"turns:h2:443?transport=tcp"}, Username: "u", Credential: "c"},
		{URLs: []string{"turns:h3:443?transport=tcp"}, Username: "u", Credential: "c"},
	}
	if got := urlsOf(offerURLs(&r, later)); !slices.Equal(got, []string{"turns:h2:443?transport=tcp"}) {
		t.Fatalf("offer %v, want h2", got)
	}
	if got := urlsOf(offerURLs(&r, turnServers())); !slices.Equal(got, []string{"stun:s1:3478", "turns:h2:443?transport=tcp"}) {
		t.Fatalf("h1 came back before it was cleared: %v", got)
	}
}

// offerURLs is the servers of an offer, for the tests that read only those.
func offerURLs(r *turnRotation, in []webrtc.ICEServer) []webrtc.ICEServer {
	out, _ := r.offer(in)
	return out
}

// A late fail for a past attempt's host never skips the current one's.
func TestAFailForAPastHostLeavesTheCurrentHostIn(t *testing.T) {
	var r turnRotation
	_, past := r.offer(turnServers()) // h1
	fresh := []webrtc.ICEServer{{URLs: []string{"turns:h2:443?transport=tcp"}, Username: "u", Credential: "c"}}
	_, cur := r.offer(fresh) // h2
	r.fail(past)
	if got := r.skippedHosts(); !slices.Equal(got, []string{"h1"}) || cur != "h2" {
		t.Fatalf("skipped %v, current %q: want [h1] skipped and h2 current", got, cur)
	}
}

func TestTurnsOn443Only(t *testing.T) {
	in := []webrtc.ICEServer{
		{URLs: []string{"stun:s1:3478"}},
		{URLs: []string{"turn:h1:443", "turns:h1:5349", "turns:h1:443?transport=tcp"}, Username: "u", Credential: "c"},
	}
	got := urlsOf(turnsOn443Only(in))
	if !slices.Equal(got, []string{"turns:h1:443?transport=tcp"}) {
		t.Fatalf("got %v", got)
	}
}

func TestAPlainSessionOffersEveryTURNHost(t *testing.T) {
	t.Setenv("OLCRTC_TEST_ICE_RELAY", "")
	s := newSilentSession(t)
	cfg, host := s.iceConfig(webrtc.Configuration{ICEServers: turnServers()})
	if !slices.Equal(urlsOf(cfg.ICEServers), urlsOf(turnServers())) {
		t.Fatalf("a plain session's servers changed: %v", urlsOf(cfg.ICEServers))
	}
	if cfg.ICETransportPolicy != webrtc.ICETransportPolicyAll || host != "" {
		t.Fatalf("policy %v, host %q", cfg.ICETransportPolicy, host)
	}
}

func TestASignalSessionOffersOneTURNHost(t *testing.T) {
	s, _ := newSignalSession(t, fakeConference, nil)
	cfg, host := s.iceConfig(webrtc.Configuration{ICEServers: turnServers()})
	want := []string{"stun:s1:3478", "turn:h1:443?transport=udp", "turns:h1:443?transport=tcp"}
	if !slices.Equal(urlsOf(cfg.ICEServers), want) {
		t.Fatalf("offered %v, want %v", urlsOf(cfg.ICEServers), want)
	}
	if host != "h1" {
		t.Fatalf("host %q, want h1", host)
	}
}

// fakeRelayProbe answers what a peer connection would.
type fakeRelayProbe struct {
	typ         webrtc.ICECandidateType
	paired      bool
	connectedAt time.Time // zero: never
}

func (f fakeRelayProbe) localCandidateType() (webrtc.ICECandidateType, bool) { return f.typ, f.paired }
func (f fakeRelayProbe) sctpConnected() bool {
	return !f.connectedAt.IsZero() && !time.Now().Before(f.connectedAt)
}

var relayNoSCTP = fakeRelayProbe{typ: webrtc.ICECandidateTypeRelay, paired: true}

// relayTestSession is a session with a 20 ms relay deadline and an attempt
// that was offered h1 (of h1, h2).
func relayTestSession(t *testing.T, signal bool) (*Session, *attempt) {
	t.Helper()
	var s *Session
	if signal {
		s, _ = newSignalSession(t, fakeConference, nil)
	} else {
		s = newSilentSession(t)
	}
	s.SetShouldReconnect(func() bool { return true })
	s.relayDeadline = 20 * time.Millisecond
	_, host := s.turns.offer(turnServers())
	att := s.newAttempt()
	att.host = host
	s.cur.Store(att)
	s.sctpPending.Store(true)
	return s, att
}

func reconnectQueuedWithin(s *Session, d time.Duration) bool {
	deadline := time.Now().Add(d)
	for time.Now().Before(deadline) {
		if s.Drain() {
			return true
		}
		time.Sleep(2 * time.Millisecond)
	}
	return false
}

func endedWithin(att *attempt, d time.Duration) bool {
	select {
	case <-att.ctx.Done():
		return true
	case <-time.After(d):
		return false
	}
}

// F2: the watch ends the attempt (a cause that names it) and requests no
// reconnect of its own.
func TestARelayPairWithoutSCTPEndsTheAttemptAndSkipsItsHost(t *testing.T) {
	logs := captureLogs(t)
	s, att := relayTestSession(t, true)
	s.onICEConnected(att, relayNoSCTP)
	if !endedWithin(att, 500*time.Millisecond) {
		t.Fatal("the attempt did not end")
	}
	if !errors.Is(context.Cause(att.ctx), errRelayNoSCTP) {
		t.Fatalf("cause %v, want errRelayNoSCTP", context.Cause(att.ctx))
	}
	if got := s.turns.skippedHosts(); !slices.Equal(got, []string{"h1"}) {
		t.Fatalf("skipped %v, want [h1]", got)
	}
	if reconnectQueuedWithin(s, 50*time.Millisecond) {
		t.Fatal("the watch requested a reconnect of its own")
	}
	text := logs.String()
	for _, want := range []string{RelayPairLog, "another TURN host", "(1 of 2 left out)"} {
		if !strings.Contains(text, want) {
			t.Errorf("log lacks %q:\n%s", want, text)
		}
	}
	for _, bad := range []string{"h1", "h2", "s1"} {
		if strings.Contains(text, bad) {
			t.Errorf("log names %q:\n%s", bad, text)
		}
	}
	assertNone(t, "the log", text)
}

// F6: with one TURN host the line says the same host is tried again.
func TestTheOnlyTURNHostIsSaidToComeAgain(t *testing.T) {
	logs := captureLogs(t)
	s, _ := relayTestSession(t, true)
	s.turns = turnRotation{}
	one := []webrtc.ICEServer{{URLs: []string{"turns:h1:443?transport=tcp"}, Username: "u", Credential: "c"}}
	_, host := s.turns.offer(one)
	att := s.newAttempt()
	att.host = host
	s.onICEConnected(att, relayNoSCTP)
	if !endedWithin(att, 500*time.Millisecond) {
		t.Fatal("the attempt did not end")
	}
	text := logs.String()
	if strings.Contains(text, "another TURN host") || !strings.Contains(text, "the only TURN host is tried again") {
		t.Fatalf("log:\n%s", text)
	}
}

func TestARelayPairWithSCTPIsLeftAlone(t *testing.T) {
	s, att := relayTestSession(t, true)
	s.onICEConnected(att, fakeRelayProbe{
		typ: webrtc.ICECandidateTypeRelay, paired: true, connectedAt: time.Now().Add(10 * time.Millisecond)})
	if endedWithin(att, 200*time.Millisecond) {
		t.Fatal("the attempt was ended")
	}
	if got := s.turns.skippedHosts(); len(got) != 0 {
		t.Fatalf("skipped %v", got)
	}
}

func TestADirectPairIsNotWatched(t *testing.T) {
	logs := captureLogs(t)
	s, att := relayTestSession(t, true)
	s.onICEConnected(att, fakeRelayProbe{typ: webrtc.ICECandidateTypeHost, paired: true})
	if endedWithin(att, 100*time.Millisecond) {
		t.Fatal("the attempt was ended")
	}
	if text := logs.String(); !strings.Contains(text, "jitsi: ICE connected over a direct pair") ||
		strings.Contains(text, RelayPairLog) {
		t.Fatalf("log:\n%s", text)
	}
}

func TestAPlainSessionLogsThePairAndIsNotWatched(t *testing.T) {
	logs := captureLogs(t)
	s, att := relayTestSession(t, false)
	s.onICEConnected(att, relayNoSCTP)
	if endedWithin(att, 100*time.Millisecond) {
		t.Fatal("the attempt was ended")
	}
	if !strings.Contains(logs.String(), "jitsi: "+RelayPairLog) {
		t.Fatalf("log lacks the relay line:\n%s", logs.String())
	}
}

// F6: the pair line is written once per peer connection.
func TestThePairLineIsWrittenOncePerAttempt(t *testing.T) {
	logs := captureLogs(t)
	s, att := relayTestSession(t, false)
	s.onICEConnected(att, relayNoSCTP)
	s.onICEConnected(att, relayNoSCTP)
	if n := strings.Count(logs.String(), RelayPairLog); n != 1 {
		t.Fatalf("the pair line was written %d times", n)
	}
}

func TestTheWatchEndsWithThePC(t *testing.T) {
	s, att := relayTestSession(t, true)
	s.relayDeadline = 100 * time.Millisecond
	s.onICEConnected(att, relayNoSCTP)
	att.cancel(nil)
	time.Sleep(250 * time.Millisecond)
	if got := s.turns.skippedHosts(); len(got) != 0 {
		t.Fatalf("skipped %v", got)
	}
	if errors.Is(context.Cause(att.ctx), errRelayNoSCTP) {
		t.Fatal("the watch ended an attempt that had already ended")
	}
}

// F1: only an attempt whose ICE never connected blames its host, once.
func TestAnAttemptThatNeverConnectedAndFailedSkipsItsHostOnce(t *testing.T) {
	s, att := relayTestSession(t, true)
	s.handleAttemptState(att, webrtc.PeerConnectionStateFailed)
	s.handleAttemptState(att, webrtc.PeerConnectionStateFailed)
	if got := s.turns.skippedHosts(); !slices.Equal(got, []string{"h1"}) {
		t.Fatalf("skipped %v, want [h1]", got)
	}
	if !reconnectQueuedWithin(s, 100*time.Millisecond) {
		t.Fatal("no reconnect queued")
	}
}

func TestAnAttemptThatConnectedAndThenFailedLeavesItsHostIn(t *testing.T) {
	logs := captureLogs(t)
	s, att := relayTestSession(t, true)
	s.onICEState(att, nil, webrtc.ICEConnectionStateConnected)
	s.handleAttemptState(att, webrtc.PeerConnectionStateFailed)
	if got := s.turns.skippedHosts(); len(got) != 0 {
		t.Fatalf("skipped %v after a connected attempt failed", got)
	}
	if strings.Contains(logs.String(), "ICE failed before any pair") {
		t.Fatalf("a false line:\n%s", logs.String())
	}
	if !reconnectQueuedWithin(s, 100*time.Millisecond) {
		t.Fatal("a failed attempt still asks for a rejoin")
	}
}

func TestADirectPairThatLaterFailedSkipsNothing(t *testing.T) {
	s, att := relayTestSession(t, true)
	s.onICEConnected(att, fakeRelayProbe{typ: webrtc.ICECandidateTypeHost, paired: true})
	att.connected.Store(true)
	s.handleAttemptState(att, webrtc.PeerConnectionStateFailed)
	if got := s.turns.skippedHosts(); len(got) != 0 {
		t.Fatalf("skipped %v", got)
	}
}

func TestAFailedICEOnAPlainSessionRotatesNothing(t *testing.T) {
	s, att := relayTestSession(t, false)
	att.host = ""
	s.handleAttemptState(att, webrtc.PeerConnectionStateFailed)
	if got := s.turns.skippedHosts(); len(got) != 0 {
		t.Fatalf("skipped %v", got)
	}
}

// The watch and the failed path blame an attempt together once.
func TestTheWatchAndTheFailedPathBlameOnce(t *testing.T) {
	s, att := relayTestSession(t, true)
	s.onICEConnected(att, relayNoSCTP)
	if !endedWithin(att, 500*time.Millisecond) {
		t.Fatal("the attempt did not end")
	}
	// the second offer is h2; a late Failed of the first attempt must not skip it
	_, next := s.turns.offer(turnServers())
	s.handleAttemptState(att, webrtc.PeerConnectionStateFailed)
	if got := s.turns.skippedHosts(); !slices.Equal(got, []string{"h1"}) || next != "h2" {
		t.Fatalf("skipped %v, next %q", got, next)
	}
}

// F3: an attempt made while the previous attempt's context is still alive is
// watched and fails its own host.
func TestAnAttemptMadeBesideALiveOneIsWatched(t *testing.T) {
	s, first := relayTestSession(t, true)
	second := s.newAttempt()
	_, second.host = s.turns.offer(turnServers())
	if first.ctx.Err() != nil {
		t.Fatal("making an attempt ended the previous one")
	}
	s.onICEConnected(second, relayNoSCTP)
	if !endedWithin(second, 500*time.Millisecond) {
		t.Fatal("the second attempt was not watched")
	}
	if got := s.turns.skippedHosts(); !slices.Equal(got, []string{"h1"}) {
		t.Fatalf("skipped %v, want [h1] (the host that attempt was offered)", got)
	}
}

// waitLikeJ stands in for the library's bridge wait: it blocks on its context
// and returns the context's error, as j's WaitBridgeSCTP does (not the cause),
// wrapped with the endpoint and the token as a real dial error would be.
func waitLikeJ(ctx context.Context, _ *j.Session) error {
	<-ctx.Done()
	return fmt.Errorf("wait on %s with tok-0123456789abcdef: %w", fakeSignal, ctx.Err())
}

// F2/G2: the attempt's bridge wait (the one function both completeJingleSetup
// and reinitiateBridge hand their context to) runs on the attempt's joined
// context: with the caller's context alive and the session reconnecting, it
// ends with the watch's deadline, says why, and the line written through
// withhold names neither a secret nor "context canceled".
func TestTheBridgeWaitEndsWithItsAttemptAndSaysWhy(t *testing.T) {
	logs := captureLogs(t)
	s, att := relayTestSession(t, true)
	s.reconnecting.Store(true)
	s.relayDeadline = 50 * time.Millisecond
	s.waitSCTP = waitLikeJ
	s.onICEConnected(att, relayNoSCTP)
	done := make(chan error, 1)
	go func() { done <- s.openAttemptBridge(t.Context(), nil, att) }()
	var err error
	select {
	case err = <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("the wait did not end with its attempt (it was handed the caller's context)")
	}
	if !errors.Is(err, errRelayNoSCTP) {
		t.Fatalf("error %q does not carry the cause", err)
	}
	if errors.Is(err, errAttemptSuperseded) {
		t.Fatal("the current attempt's wait was called superseded")
	}
	s.SetShouldReconnect(func() bool { return true })
	s.setupFailed(err)
	text := logs.String()
	if !strings.Contains(text, "jitsi: jingle setup failed: ") || !strings.Contains(text, errRelayNoSCTP.Error()) ||
		strings.Contains(text, "context canceled") {
		t.Fatalf("log:\n%s", text)
	}
	assertNone(t, "the log", text)
	if out, host := s.turns.offer(turnServers()); host != "h2" || slices.Contains(urlsOf(out), "turns:h1:443?transport=tcp") {
		t.Fatalf("the next attempt is offered %q", host)
	}
}

// F2/G2: a first join asks for exactly one reconnect; a wait that ends late
// for a superseded attempt asks for none (bridgeEnded is consulted).
func TestAFirstJoinRotationRequestsOneReconnect(t *testing.T) {
	s, att := relayTestSession(t, true)
	var asked atomic.Int32
	s.SetShouldReconnect(func() bool { asked.Add(1); return true })
	s.waitSCTP = waitLikeJ
	s.onICEConnected(att, relayNoSCTP)
	s.setupFailed(s.openAttemptBridge(t.Context(), nil, att))
	if n := asked.Load(); n != 1 {
		t.Fatalf("%d reconnects asked, want 1", n)
	}
	// the session moves on; the old attempt's wait ends late
	old := s.newAttempt()
	s.cur.Store(old)
	s.cur.Store(s.newAttempt())
	s.waitSCTP = func(context.Context, *j.Session) error { return errors.New("deadline") }
	err := s.openAttemptBridge(t.Context(), nil, old)
	if !errors.Is(err, errAttemptSuperseded) {
		t.Fatalf("error %v, want superseded", err)
	}
	s.setupFailed(err)
	if n := asked.Load(); n != 1 {
		t.Fatalf("a superseded attempt's wait asked again: %d", n)
	}
}

// A bridge that opens clears sctpPending and returns nil.
func TestAnOpenedBridgeClearsSCTPPending(t *testing.T) {
	s, att := relayTestSession(t, true)
	s.waitSCTP = func(context.Context, *j.Session) error { return nil }
	if err := s.openAttemptBridge(t.Context(), nil, att); err != nil {
		t.Fatal(err)
	}
	if s.sctpPending.Load() {
		t.Fatal("sctpPending is still set")
	}
}

// completeJingleSetup and reinitiateBridge need a live j.Session (they read its
// ColibriWS and negotiate a real peer connection), so they cannot be driven
// here; both must hand the wait to openAttemptBridge and never to the
// library's wait directly, which this source check holds them to.
func TestBothBridgeWaitsGoThroughTheAttempt(t *testing.T) {
	for _, file := range []string{"negotiate.go", "reconnect.go"} {
		src, err := os.ReadFile(file)
		if err != nil {
			t.Fatal(err)
		}
		if !strings.Contains(string(src), "s.openAttemptBridge(ctx, jSess, att)") {
			t.Errorf("%s does not call openAttemptBridge with its attempt", file)
		}
		if strings.Contains(string(src), "s.openBridgeSCTP(") {
			t.Errorf("%s hands the library's bridge wait a context of its own", file)
		}
	}
}

// G1: a state from an attempt that is not the session's current one asks for
// nothing; the current one's Failed asks exactly once. Plain sessions too.
func TestASupersededAttemptsFailedRequestsNothing(t *testing.T) {
	for _, signal := range []bool{true, false} {
		t.Run(fmt.Sprintf("signal=%v", signal), func(t *testing.T) {
			s, a := relayTestSession(t, signal)
			var asked atomic.Int32
			s.SetShouldReconnect(func() bool { asked.Add(1); return true })
			b := s.newAttempt()
			s.cur.Store(b)
			s.handleAttemptState(a, webrtc.PeerConnectionStateFailed)
			if n := asked.Load(); n != 0 {
				t.Fatalf("a superseded attempt's Failed asked %d times", n)
			}
			if b.ctx.Err() != nil || b.blamed.Load() {
				t.Fatal("the current attempt was touched")
			}
			s.handleAttemptState(b, webrtc.PeerConnectionStateFailed)
			if n := asked.Load(); n != 1 {
				t.Fatalf("the current attempt's Failed asked %d times, want 1", n)
			}
		})
	}
}
