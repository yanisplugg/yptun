package jitsi

import (
	"context"
	"errors"
	"fmt"
	"net"
	"slices"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/pion/webrtc/v4"

	"github.com/openlibrecommunity/olcrtc/internal/logger"
	"github.com/openlibrecommunity/olcrtc/internal/testhooks"
)

// ai-generated: whole file (Kontur Talk engine, Task 7).
//
// pion does not record which TURN server a relay candidate came from, so a
// signal session offers one TURN host per attempt: a relay pair is then that
// host's. A host whose relay pair never brought SCTP up is left out of the
// next attempts. The rotation lives on the Session and so outlives a rejoin;
// it is keyed by host name, so a fresh set of ICE servers that names hosts it
// never saw simply offers the first of them, and a skipped host stays skipped
// whether a later list names it or not.

// relaySCTPDeadline is how long a relay pair may take to bring SCTP up.
const relaySCTPDeadline = 5 * time.Second

// RelayPairLog is the line (after "jitsi: ") a session writes when ICE
// connected over a relay pair. The gate reads it.
const RelayPairLog = "ICE connected over a relay pair"

const (
	directPairLog = "ICE connected over a direct pair"
	tlsPort443    = "443"
)

// turnRotation chooses the one TURN host an attempt offers. skipped is never
// pruned: a host stays skipped when a later list leaves it out, and comes back
// skipped when a list names it again; the set is cleared only when every host
// of the current list is skipped.
type turnRotation struct {
	mu      sync.Mutex
	skipped map[string]bool
	current []string
}

// turnURLHost is the host of a turn: or turns: URL, lowercased; "" for any
// other URL.
func turnURLHost(u string) string {
	host, _ := turnURLHostPort(u)
	return host
}

func turnURLHostPort(u string) (string, string) {
	scheme, rest, ok := strings.Cut(u, ":")
	if !ok || (!strings.EqualFold(scheme, "turn") && !strings.EqualFold(scheme, "turns")) {
		return "", ""
	}
	rest, _, _ = strings.Cut(rest, "?")
	host, port, err := net.SplitHostPort(rest)
	if err != nil {
		return strings.ToLower(rest), ""
	}
	return strings.ToLower(host), port
}

// offer keeps every non-TURN URL and the TURN URLs of one host: the first, in
// the order offered, that is not skipped; it returns the servers and that host
// ("" when the list names no TURN host). When every host of the list is
// skipped the set is cleared and the first host is offered again.
func (r *turnRotation) offer(in []webrtc.ICEServer) ([]webrtc.ICEServer, string) {
	var hosts []string
	for _, srv := range in {
		for _, u := range srv.URLs {
			if h := turnURLHost(u); h != "" && !slices.Contains(hosts, h) {
				hosts = append(hosts, h)
			}
		}
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	r.current = hosts
	if len(hosts) == 0 {
		return in, ""
	}
	chosen := ""
	for _, h := range hosts {
		if !r.skipped[h] {
			chosen = h
			break
		}
	}
	if chosen == "" {
		clear(r.skipped)
		chosen = hosts[0]
	}
	return filterTURN(in, func(u string) bool { return turnURLHost(u) == chosen }), chosen
}

// filterTURN keeps every non-TURN URL and the TURN URLs keep accepts, and
// drops the servers left with no URL.
func filterTURN(in []webrtc.ICEServer, keep func(url string) bool) []webrtc.ICEServer {
	out := make([]webrtc.ICEServer, 0, len(in))
	for _, srv := range in {
		urls := make([]string, 0, len(srv.URLs))
		for _, u := range srv.URLs {
			if turnURLHost(u) == "" || keep(u) {
				urls = append(urls, u)
			}
		}
		if len(urls) == 0 {
			continue
		}
		srv.URLs = urls
		out = append(out, srv)
	}
	return out
}

// fail skips host, the one an attempt was offered, and reports how many hosts
// of the current list are now left out of how many it names. A call from a
// past attempt names that attempt's host, so it cannot skip another's.
func (r *turnRotation) fail(host string) (int, int) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if host == "" {
		return 0, 0
	}
	if r.skipped == nil {
		r.skipped = map[string]bool{}
	}
	r.skipped[host] = true
	left := 0
	for _, h := range r.current {
		if r.skipped[h] {
			left++
		}
	}
	return left, len(r.current)
}

// skippedHosts are the hosts now left out, sorted.
func (r *turnRotation) skippedHosts() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]string, 0, len(r.skipped))
	for h := range r.skipped {
		out = append(out, h)
	}
	slices.Sort(out)
	return out
}

// turnsOn443Only keeps only the turns:<host>:443 URLs, whatever their
// transport, and drops every server left with none.
func turnsOn443Only(in []webrtc.ICEServer) []webrtc.ICEServer {
	out := make([]webrtc.ICEServer, 0, len(in))
	for _, srv := range in {
		var urls []string
		for _, u := range srv.URLs {
			if !strings.HasPrefix(strings.ToLower(u), "turns:") {
				continue
			}
			if _, port := turnURLHostPort(u); port == tlsPort443 {
				urls = append(urls, u)
			}
		}
		if len(urls) == 0 {
			continue
		}
		srv.URLs = urls
		out = append(out, srv)
	}
	return out
}

// iceConfig applies the session's ICE policy to the library's configuration:
// the test hook's relay-only turns:443 servers (any session), then, for a
// signal session only, the rotation's one TURN host, returned with the
// configuration ("" for a plain session or a list with no TURN host). A plain
// session's servers are otherwise untouched.
func (s *Session) iceConfig(c webrtc.Configuration) (webrtc.Configuration, string) {
	if testhooks.ICERelayTURNS443() {
		c.ICEServers = turnsOn443Only(c.ICEServers)
		c.ICETransportPolicy = webrtc.ICETransportPolicyRelay
	}
	host := ""
	if s.signalSession() {
		c.ICEServers, host = s.turns.offer(c.ICEServers)
	}
	return c, host
}

// errRelayNoSCTP is the cause the watch ends an attempt with.
var errRelayNoSCTP = errors.New("the relay pair carried no SCTP")

// errAttemptSuperseded marks a bridge wait that ended for an attempt that is
// no longer the session's current one.
var errAttemptSuperseded = errors.New("the attempt was superseded")

// attempt is one peer connection's try: made in negotiatePC before the
// handlers are wired, it holds the TURN host it was offered ("" for none), its
// context (cancel takes a cause) and whether its ICE ever connected. The ICE
// and state closures, the relay watch and the bridge wait of the attempt hold
// it, never the session's "current" fields.
type attempt struct {
	host      string
	ctx       context.Context //nolint:containedctx // the attempt's lifetime is its context
	cancel    context.CancelCauseFunc
	connected atomic.Bool
	blamed    atomic.Bool
	pairLog   atomic.Bool
}

func (s *Session) newAttempt() *attempt {
	parent := s.runCtx
	if parent == nil {
		parent = context.Background()
	}
	ctx, cancel := context.WithCancelCause(parent)
	return &attempt{ctx: ctx, cancel: cancel}
}

// join is ctx that also ends with the attempt, carrying its cause; the
// returned stop releases it. A nil attempt gives ctx back.
func (a *attempt) join(ctx context.Context) (context.Context, func()) {
	if a == nil {
		return ctx, func() {}
	}
	joined, cancel := context.WithCancelCause(ctx)
	stop := context.AfterFunc(a.ctx, func() { cancel(context.Cause(a.ctx)) })
	return joined, func() {
		stop()
		cancel(nil)
	}
}

// blame skips the attempt's host, once for the attempt, and reports whether
// it did and how many hosts are left out of how many.
func (s *Session) blame(a *attempt) (int, int, bool) {
	if a == nil || a.host == "" || !a.blamed.CompareAndSwap(false, true) {
		return 0, 0, false
	}
	skipped, of := s.turns.fail(a.host)
	return skipped, of, true
}

// nextHostText says what the next attempt will do.
func nextHostText(skipped, of int) string {
	switch {
	case of <= 1:
		return "the only TURN host is tried again"
	case skipped >= of:
		return "every TURN host failed, starting over"
	}
	return "another TURN host next attempt (" + strconv.Itoa(skipped) + " of " + strconv.Itoa(of) + " left out)"
}

// relayProbe is what the watch asks a peer connection.
type relayProbe interface {
	// localCandidateType is the type of the selected pair's local candidate;
	// false while no pair is selected.
	localCandidateType() (webrtc.ICECandidateType, bool)
	sctpConnected() bool
}

type pcProbe struct{ pc *webrtc.PeerConnection }

func (p pcProbe) localCandidateType() (webrtc.ICECandidateType, bool) {
	return selectedLocalType(p.pc)
}

func (p pcProbe) sctpConnected() bool {
	if p.pc == nil {
		return false
	}
	sctp := p.pc.SCTP()
	return sctp != nil && sctp.State() == webrtc.SCTPTransportStateConnected
}

// selectedLocalType is the local candidate type of pc's selected pair.
func selectedLocalType(pc *webrtc.PeerConnection) (webrtc.ICECandidateType, bool) {
	if pc == nil || pc.SCTP() == nil || pc.SCTP().Transport() == nil {
		return 0, false
	}
	ice := pc.SCTP().Transport().ICETransport()
	if ice == nil {
		return 0, false
	}
	pair, err := ice.GetSelectedCandidatePair()
	if err != nil || pair == nil || pair.Local == nil {
		return 0, false
	}
	return pair.Local.Typ, true
}

// onICEState is the ICE state handler of the attempt's peer connection.
func (s *Session) onICEState(att *attempt, pc *webrtc.PeerConnection, state webrtc.ICEConnectionState) {
	logger.Debugf("jitsi ICE state: %s", state)
	if state != webrtc.ICEConnectionStateConnected {
		return
	}
	att.connected.Store(true)
	s.onICEConnected(att, pcProbe{pc})
}

// onICEConnected logs the kind of pair the attempt's ICE connected over, once
// per attempt, candidate types only, never an address; a signal session still
// waiting for SCTP over a relay pair watches it.
func (s *Session) onICEConnected(att *attempt, p relayProbe) {
	typ, ok := p.localCandidateType()
	if !ok || !att.pairLog.CompareAndSwap(false, true) {
		return
	}
	if typ != webrtc.ICECandidateTypeRelay {
		logger.Infof("jitsi: %s", directPairLog)
		return
	}
	logger.Infof("jitsi: %s", RelayPairLog)
	if s.signalSession() && s.sctpPending.Load() {
		s.goLaunch(func() { s.watchRelayPair(att, p) })
	}
}

// watchRelayPair leaves the attempt's TURN host out of the next attempts and
// ends the attempt when its relay pair has carried no SCTP by the deadline. It
// requests no reconnect: the attempt's bridge wait ends with the attempt, and
// the paths that handle a failed bridge open move on.
func (s *Session) watchRelayPair(att *attempt, p relayProbe) {
	d := s.relayDeadline
	if d <= 0 {
		d = relaySCTPDeadline
	}
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-att.ctx.Done():
		return
	case <-timer.C:
	}
	if att.ctx.Err() != nil || s.closed.Load() || p.sctpConnected() {
		return
	}
	if skipped, of, ok := s.blame(att); ok {
		logger.Warnf("jitsi: the relay pair carried no SCTP for %s - %s", d, nextHostText(skipped, of))
	}
	att.cancel(errRelayNoSCTP)
}

// noteFailedICE leaves the attempt's TURN host out when its ICE failed
// without ever connecting: with one host per attempt a dead host would
// otherwise be retried forever. An attempt that connected, over any pair,
// blames nothing.
func (s *Session) noteFailedICE(att *attempt) {
	if att == nil || att.connected.Load() {
		return
	}
	if skipped, of, ok := s.blame(att); ok {
		logger.Warnf("jitsi: ICE never connected - %s", nextHostText(skipped, of))
	}
}

// bridgeEnded is the error of a bridge wait that ended for att: the error
// itself while att is the session's current attempt, errAttemptSuperseded
// (wrapping it) when a newer attempt or a teardown has replaced it.
func (s *Session) bridgeEnded(att *attempt, err error) error {
	if att != nil && s.cur.Load() != att {
		return fmt.Errorf("%w: %w", errAttemptSuperseded, err)
	}
	return err
}
