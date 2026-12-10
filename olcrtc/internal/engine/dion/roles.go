// Portions adapted from kulikov0/whitelist-bypass (MIT), relay/dion.

package dion

import (
	"context"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/pion/interceptor"
	"github.com/pion/webrtc/v4"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
	"github.com/openlibrecommunity/olcrtc/internal/logger"
)

const (
	// codecVP8 is how client_stat names the codec.
	codecVP8 = "VP8"
	// maxSlotRetries bounds how often a refused camera subscription is tried again.
	maxSlotRetries = 5
	statFPS        = 25
)

// guestEntry is a participant the call announced.
type guestEntry struct {
	sessionID, userID, name string
}

// generation is everything one join owns, so tearing it down takes the whole
// attempt and nothing crosses attempts.
type generation struct {
	s         *Session
	sig       *signal
	sessionID string
	sendMid   int
	server    bool
	// The cadences, read once so a join never sees them change under it.
	speakersDelay, statDelay, statPeriod, retry time.Duration

	ctx    context.Context //nolint:containedctx // the join's lifetime, ended by teardown
	cancel context.CancelFunc

	mu sync.Mutex
	pc *webrtc.PeerConnection
	// ready is set once ICE connected and the role's first actions ran.
	ready bool

	// server: the participants in the order they joined and the camera slot
	// each holds.
	order    []string
	guests   map[string]guestEntry
	slotOf   map[string]int
	warned   map[string]bool
	failures map[string]int
	// departed: sessions that left this join, so an answer composed before
	// they left cannot bring them back.
	departed map[string]bool
	// camOK marks the guests whose camera subscription the call confirmed.
	camOK map[string]bool
	// screenSharing (server): a speakers answer named this join as the sharer.
	screenSharing bool
	// lastSwitch (server): when this join last sent screensharing_switch_on.
	lastSwitch time.Time
	// everConfirmed: the call named this join the sharer at least once;
	// dropLogged: its dropping the share afterwards has been logged.
	everConfirmed, dropLogged bool
	// callEnded: the call itself ended this join (kicked, socket gone).
	callEnded atomic.Bool
	// stale (client): sharer sessions that sent nothing for stallAfter; an
	// answer naming one counts as no sharer until DION drops it.
	// A mark clears when that sharer's video arrives after it, and expires
	// after staleExpiry so a sharer is asked for again.
	stale       map[string]time.Time
	okAt        time.Time
	rx          *rxClock
	stallAfter  time.Duration
	staleExpiry time.Duration

	// client: the screen share asked for and whether DION confirmed it.
	sharer   guestEntry
	screenOK bool
	// lastTry is when the client last asked the call about the screen share.
	lastTry time.Time

	joined chan youJoined
	answer chan sdpAnswer

	connected     chan struct{}
	connectedOnce sync.Once
	failed        chan struct{}
	failedOnce    sync.Once
	done          chan struct{}
	doneOnce      sync.Once
	lostOnce      sync.Once
}

func newGeneration(s *Session, sig *signal, sessionID string) *generation {
	g := &generation{
		s: s, sig: sig, sessionID: sessionID,
		server:        s.cfg.ServerSide,
		speakersDelay: speakersAfterICE, statDelay: statFirst, statPeriod: statEvery, retry: screenRetry,
		sendMid: cameraSendMid,
		guests:  map[string]guestEntry{}, slotOf: map[string]int{},
		warned: map[string]bool{}, departed: map[string]bool{}, failures: map[string]int{}, camOK: map[string]bool{},
		stale: map[string]time.Time{}, rx: newRxClock(),
		stallAfter: stallAfter, staleExpiry: staleExpiry,
		joined: make(chan youJoined, 1), answer: make(chan sdpAnswer, 1),
		connected: make(chan struct{}), failed: make(chan struct{}), done: make(chan struct{}),
	}
	if g.server {
		g.sendMid = screenSendMid
	}
	sig.setSelf(sessionID)
	g.ctx, g.cancel = context.WithCancel(context.Background())
	return g
}

func (g *generation) isDone() bool {
	select {
	case <-g.done:
		return true
	default:
		return false
	}
}

func (g *generation) wasConnected() bool {
	select {
	case <-g.connected:
		return true
	default:
		return false
	}
}

func (g *generation) connectedNow() bool {
	if g.isDone() {
		return false
	}
	g.mu.Lock()
	pc := g.pc
	g.mu.Unlock()
	return pc != nil && pc.ConnectionState() == webrtc.PeerConnectionStateConnected
}

func (g *generation) teardown() {
	g.doneOnce.Do(func() { close(g.done) })
	g.cancel()
	g.mu.Lock()
	pc := g.pc
	g.mu.Unlock()
	_ = g.sig.close()
	if pc != nil {
		_ = pc.Close()
	}
}

// lose reports that this join is over: Connect hears it if the join never got
// as far as connecting, the supervisor if it did.
func (g *generation) lose(reason string) {
	g.lostOnce.Do(func() {
		if g.isDone() {
			return
		}
		logger.Infof("dion: join lost: %s", reason)
		if !g.wasConnected() {
			g.failedOnce.Do(func() { close(g.failed) })
			return
		}
		g.s.reconnectAttempt(g)
	})
}

// run reads the signalling socket's events until it ends.
func (g *generation) run() {
	for ev := range g.sig.events() {
		switch e := ev.(type) {
		case youJoined:
			select {
			case g.joined <- e:
			default:
			}
		case sdpAnswer:
			select {
			case g.answer <- e:
			default:
			}
		case speakerJoined:
			g.onSpeakerJoined(e)
		case speakerLeft:
			g.onSpeakerLeft(e)
		case speakers:
			g.onSpeakers(e)
		case subscribeResult:
			g.onSubscribeResult(e)
		case screenSwitchResult:
			g.onSwitchResult(e)
		case kicked:
			g.callEnded.Store(true)
			g.lose("the call was ended (you_kicked)")
		case closed:
			g.callEnded.Store(true)
			g.lose(fmt.Sprintf("signalling socket closed: %v", e.err))
		}
	}
}

// join runs the sequence after the socket is up.
func (g *generation) join(ctx context.Context, eventID string) error {
	if err := g.sig.subscribe(eventID, g.sessionID); err != nil {
		return err
	}
	var yj youJoined
	if err := wait(ctx, g, joinWait, g.joined, &yj); err != nil {
		return waitError(err, ErrNoYouJoined)
	}
	logger.Debugf("dion: you_joined, %d ice servers", len(yj.ICE))

	api, err := g.s.newAPI(g.rx)
	if err != nil {
		return err
	}
	servers := make([]webrtc.ICEServer, 0, len(yj.ICE))
	for _, srv := range yj.ICE {
		servers = append(servers, webrtc.ICEServer{URLs: srv.URLs, Username: srv.Username, Credential: srv.Credential})
	}
	p, err := buildPeer(api, engine.NormaliseICEServers(servers))
	if err != nil {
		return err
	}
	g.mu.Lock()
	g.pc = p.pc
	g.mu.Unlock()
	if g.isDone() {
		return ErrSessionClosed
	}

	err = g.attachTrack(p)
	if err != nil {
		return err
	}
	g.watch(p.pc)
	pending := &candidates{g: g}
	p.pc.OnICECandidate(pending.add)

	envelope, descs, err := p.createOffer()
	if err != nil {
		return err
	}
	if err := g.sig.sendOffer(envelope, descs, dataChannels); err != nil {
		return err
	}
	var ans sdpAnswer
	if err := wait(ctx, g, answerWait, g.answer, &ans); err != nil {
		return waitError(err, ErrNoAnswer)
	}
	if err := p.applyAnswer(ans.SDP); err != nil {
		return err
	}
	pending.open()

	if err := g.awaitConnected(ctx); err != nil {
		return err
	}
	g.becomeReady()
	return nil
}

// wait takes one value from ch, or says why none came.
func wait[T any](ctx context.Context, g *generation, d time.Duration, ch <-chan T, out *T) error {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case v := <-ch:
		*out = v
		return nil
	case <-g.failed:
		return errFailed
	case <-g.done:
		return ErrSessionClosed
	case <-ctx.Done():
		return fmt.Errorf("dion: wait: %w", ctx.Err())
	case <-timer.C:
		return errTimedOut
	}
}

var (
	errFailed   = errors.New("join lost")
	errTimedOut = errors.New("timed out")
)

func waitError(err, timeout error) error {
	switch {
	case errors.Is(err, errTimedOut):
		return timeout
	case errors.Is(err, errFailed):
		return fmt.Errorf("%w: the call ended the join", timeout)
	}
	return err
}

func (g *generation) awaitConnected(ctx context.Context) error {
	timer := time.NewTimer(iceWait)
	defer timer.Stop()
	select {
	case <-g.connected:
		return nil
	case <-g.failed:
		return ErrConnectFailed
	case <-g.done:
		return ErrSessionClosed
	case <-ctx.Done():
		return fmt.Errorf("dion: connect wait: %w", ctx.Err())
	case <-timer.C:
		return ErrConnectTimeout
	}
}

// attachTrack puts the engine's track on the send line of this side's role.
func (g *generation) attachTrack(p *peer) error {
	var track webrtc.TrackLocal
	g.s.video.RangeVideoTracks(func(t webrtc.TrackLocal, _ bool) {
		if track == nil {
			track = t
		}
	})
	if track == nil {
		return ErrNoVideoTrack
	}
	sender := p.transceivers[g.sendMid].Sender()
	if sender == nil {
		return fmt.Errorf("%w: mid %d", ErrNoSender, g.sendMid)
	}
	if err := sender.ReplaceTrack(track); err != nil {
		return fmt.Errorf("dion: publish on mid %d: %w", g.sendMid, err)
	}
	go g.s.readRTCP(sender)
	return nil
}

// watch wires the peer connection's tracks and states to the session.
func (g *generation) watch(pc *webrtc.PeerConnection) {
	pc.OnTrack(func(track *webrtc.TrackRemote, receiver *webrtc.RTPReceiver) {
		if logger.IsVerbose() {
			logger.Debugf("dion: remote track kind=%s mid=%s codec=%s ssrc=%d",
				track.Kind(), receiverMid(pc, receiver), track.Codec().MimeType, track.SSRC())
		}
		if !g.server && track.Kind() == webrtc.RTPCodecTypeVideo {
			for _, tr := range pc.GetTransceivers() {
				if tr.Receiver() == receiver && tr.Mid() == strconv.Itoa(screenRecvMid) {
					g.rx.watch(uint32(track.SSRC()))
				}
			}
		}
		handler := g.s.video.VideoTrackHandler()
		if handler != nil && track.Kind() == webrtc.RTPCodecTypeVideo &&
			strings.EqualFold(track.Codec().MimeType, webrtc.MimeTypeVP8) {
			handler(track, receiver)
			return
		}
		go drain(track)
	})
	pc.OnICEConnectionStateChange(func(state webrtc.ICEConnectionState) {
		logger.Debugf("dion: ice %s", state)
		switch state {
		case webrtc.ICEConnectionStateConnected, webrtc.ICEConnectionStateCompleted:
			g.connectedOnce.Do(func() { close(g.connected) })
		case webrtc.ICEConnectionStateFailed:
			g.lose("ICE failed")
		case webrtc.ICEConnectionStateNew, webrtc.ICEConnectionStateChecking,
			webrtc.ICEConnectionStateDisconnected, webrtc.ICEConnectionStateClosed,
			webrtc.ICEConnectionStateUnknown:
		}
	})
	pc.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		logger.Debugf("dion: peer connection %s", state)
		if state == webrtc.PeerConnectionStateFailed || state == webrtc.PeerConnectionStateClosed {
			g.lose("peer connection " + state.String())
		}
	})
}

// receiverMid is the mid of the line a receiver belongs to, "?" if none.
func receiverMid(pc *webrtc.PeerConnection, receiver *webrtc.RTPReceiver) string {
	for _, tr := range pc.GetTransceivers() {
		if tr.Receiver() == receiver {
			return tr.Mid()
		}
	}
	return "?"
}

// candidates holds local candidates back until the answer is applied, then
// trickles every one to the call.
type candidates struct {
	g       *generation
	mu      sync.Mutex
	pending []iceCandidate
	opened  bool
}

func (c *candidates) add(cand *webrtc.ICECandidate) {
	if cand == nil {
		return
	}
	init := cand.ToJSON()
	ic := iceCandidate{Candidate: init.Candidate, SDPMid: init.SDPMid, SDPMLineIndex: init.SDPMLineIndex}
	if init.UsernameFragment != nil {
		ic.UsernameFragment = *init.UsernameFragment
	}
	c.mu.Lock()
	if !c.opened {
		c.pending = append(c.pending, ic)
		c.mu.Unlock()
		return
	}
	c.mu.Unlock()
	c.send([]iceCandidate{ic})
}

func (c *candidates) open() {
	c.mu.Lock()
	c.opened = true
	batch := c.pending
	c.pending = nil
	c.mu.Unlock()
	if len(batch) > 0 {
		c.send(batch)
	}
}

func (c *candidates) send(batch []iceCandidate) {
	if err := c.g.sig.sendCandidates(batch); err != nil {
		logger.Debugf("dion: send candidates: %v", err)
	}
}

// becomeReady runs once ICE has connected: the role's first moves, the
// speakers query and the stats.
func (g *generation) becomeReady() {
	if g.server {
		// The call shows a screen share only once the sharer says so.
		g.switchOn()
	} else {
		g.try("cam_state_change", g.sig.camOn)
		go g.watchStall()
	}
	g.mu.Lock()
	g.ready = true
	g.mu.Unlock()
	if g.server {
		g.placeGuests()
	}
	go g.afterICE()
	go g.reportStats()
}

func (g *generation) try(what string, fn func() error) {
	if err := fn(); err != nil {
		logger.Debugf("dion: %s: %v", what, err)
	}
}

func (g *generation) alive() bool { return g.ctx.Err() == nil }

// afterICE asks who is in the call once the media has had a moment to come up:
// DION answers a speakers query sent earlier with nothing.
func (g *generation) afterICE() {
	select {
	case <-g.ctx.Done():
		return
	case <-time.After(g.speakersDelay):
	}
	g.keepAsking()
}

// keepAsking asks the call who is in it, and goes on every retry period until
// what this role waits for has come: the first speakers answer on the server;
// on the client a confirmed screen share, with the request for it repeated
// while a sharer is known. A refusal or no answer never ends it.
func (g *generation) keepAsking() {
	for {
		g.mu.Lock()
		sh, ok, shared := g.sharer, g.screenOK, g.screenSharing
		g.mu.Unlock()
		wait := g.retry
		asked := time.Now()
		switch {
		case g.server:
			g.try("speakers state", g.sig.speakersState)
			if shared {
				wait = g.statPeriod
			}
		case !ok:
			g.try("speakers state", g.sig.speakersState)
			if sh.sessionID != "" {
				g.askScreenShare(sh)
			}
		}
		if !g.sleepRetry(wait) {
			return
		}
		// A confirmation that came in while sleeping slows the server down.
		for g.server {
			g.mu.Lock()
			shared := g.screenSharing
			g.mu.Unlock()
			left := g.statPeriod - time.Since(asked)
			if !shared || left <= 0 {
				break
			}
			if !g.sleepRetry(left) {
				return
			}
		}
	}
}

// sleepRetry waits one retry period, longer while the last screen share
// request is younger than that, so two requests are never closer than a
// period. It reports false once the join ends.
func (g *generation) sleepRetry(wait time.Duration) bool {
	for {
		select {
		case <-g.ctx.Done():
			return false
		case <-time.After(wait):
		}
		g.mu.Lock()
		left := time.Until(g.lastTry.Add(g.retry))
		g.mu.Unlock()
		if left <= 0 || g.server {
			return true
		}
		wait = left
	}
}

// isMe is true for this join's session and every session this Session used
// before: DION keeps an old one listed for a while after a rejoin.
func (g *generation) isMe(id string) bool {
	return id == "" || id == g.sessionID || g.s.wasMine(id)
}

func (g *generation) isReady() bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	return g.ready
}

// --- events -----------------------------------------------------------

func (g *generation) onSpeakerJoined(e speakerJoined) {
	if g.isMe(e.SessionID) {
		return
	}
	if g.server {
		g.addGuest(guestEntry{sessionID: e.SessionID, userID: e.UserID, name: e.Name})
		g.placeGuests()
		return
	}
	if g.isReady() {
		g.try("speakers state", g.sig.speakersState)
	}
}

func (g *generation) onSpeakerLeft(e speakerLeft) {
	if g.server {
		g.mu.Lock()
		g.departed[e.SessionID] = true
		g.removeGuestLocked(e.SessionID)
		g.mu.Unlock()
		g.placeGuests()
		return
	}
	g.mu.Lock()
	if g.sharer.sessionID == e.SessionID {
		g.clearSharerLocked()
	}
	ready := g.ready
	g.mu.Unlock()
	if ready {
		g.try("speakers state", g.sig.speakersState)
	}
}

func (g *generation) onSpeakers(e speakers) {
	if g.server {
		g.onServerSpeakers(e)
		return
	}
	g.onClientSpeakers(e)
}

func (g *generation) onServerSpeakers(e speakers) {
	listed := make(map[string]bool, len(e.List))
	for _, sp := range e.List {
		listed[sp.SessionID] = true
		if !g.isMe(sp.SessionID) {
			g.addListedGuest(guestEntry{sessionID: sp.SessionID, userID: sp.UserID, name: sp.Name})
			if sp.Cam {
				// Its camera is on: the fast retries start afresh. Without
				// this a phone slow to come up is asked only once a poll.
				g.mu.Lock()
				delete(g.failures, sp.SessionID)
				g.mu.Unlock()
			}
		}
	}
	// The call's list is the truth: a guest it does not name is gone, even if
	// its speaker_left was never heard.
	g.mu.Lock()
	for _, id := range append([]string(nil), g.order...) {
		if !listed[id] {
			g.removeGuestLocked(id)
		}
	}
	g.mu.Unlock()
	// The screen share is confirmed by the answer, not assumed: while another
	// session (or none) holds it, switch ours on again.
	confirmed := e.Sharer != nil && e.Sharer.SessionID == g.sessionID
	g.mu.Lock()
	g.screenSharing = confirmed
	dropped := !confirmed && g.everConfirmed && !g.dropLogged
	g.everConfirmed = g.everConfirmed || confirmed
	g.dropLogged = g.dropLogged || dropped
	g.mu.Unlock()
	if dropped {
		logger.Infof("dion: screen share dropped by the call after it was confirmed; switching it on again")
	}
	if !confirmed {
		g.switchOn()
	}
	g.placeGuests()
}

func (g *generation) onClientSpeakers(e speakers) {
	g.mu.Lock()
	listed := make(map[string]bool, len(e.List)+1)
	for _, sp := range e.List {
		listed[sp.SessionID] = true
	}
	if e.Sharer != nil {
		listed[e.Sharer.SessionID] = true
	}
	for id, at := range g.stale {
		if !listed[id] || time.Since(at) > g.staleExpiry {
			delete(g.stale, id)
		}
	}
	none := e.Sharer == nil
	if !none {
		_, none = g.stale[e.Sharer.SessionID]
	}
	if none {
		// Nobody shares: a sharer asked for earlier is gone.
		g.clearSharerLocked()
	}
	g.mu.Unlock()
	if none || g.isMe(e.Sharer.SessionID) {
		return
	}
	g.mu.Lock()
	if !g.ready || g.sharer.sessionID == e.Sharer.SessionID {
		g.mu.Unlock()
		return
	}
	g.clearSharerLocked()
	g.sharer = guestEntry{sessionID: e.Sharer.SessionID, userID: e.Sharer.UserID, name: e.Sharer.Name}
	sh := g.sharer
	g.mu.Unlock()
	g.askScreenShare(sh)
}

func (g *generation) onSubscribeResult(r subscribeResult) {
	if r.RPC == methodScreenRsp && !g.server {
		g.onScreenResult(r)
		return
	}
	if r.RPC == methodVideoRsp && g.server {
		g.onCameraResult(r)
	}
}

// --- server: cameras ------------------------------------------------------

// addListedGuest adds a guest a speakers answer names, unless it left since.
func (g *generation) addListedGuest(e guestEntry) {
	g.mu.Lock()
	gone := g.departed[e.sessionID]
	g.mu.Unlock()
	if !gone {
		g.addGuest(e)
	}
}

func (g *generation) removeGuestLocked(id string) {
	delete(g.guests, id)
	delete(g.slotOf, id)
	delete(g.warned, id)
	delete(g.failures, id)
	delete(g.camOK, id)
	for i, o := range g.order {
		if o == id {
			g.order = append(g.order[:i], g.order[i+1:]...)
			break
		}
	}
}

func (g *generation) addGuest(e guestEntry) {
	g.mu.Lock()
	defer g.mu.Unlock()
	delete(g.departed, e.sessionID)
	if _, ok := g.guests[e.sessionID]; !ok {
		g.order = append(g.order, e.sessionID)
	}
	g.guests[e.sessionID] = e
}

func (g *generation) freeSlotLocked() (int, bool) {
	taken := make(map[int]bool, len(g.slotOf))
	for _, m := range g.slotOf {
		taken[m] = true
	}
	for _, m := range slotMids {
		if !taken[m] {
			return m, true
		}
	}
	return 0, false
}

// placeGuests gives every guest without a slot the next free camera slot and
// asks the call for its video there.
func (g *generation) placeGuests() {
	type ask struct {
		e   guestEntry
		mid int
	}
	var asks []ask
	g.mu.Lock()
	if !g.ready {
		g.mu.Unlock()
		return
	}
	for _, id := range g.order {
		if _, has := g.slotOf[id]; has {
			continue
		}
		mid, ok := g.freeSlotLocked()
		if !ok {
			if !g.warned[id] {
				g.warned[id] = true
				logger.Infof("dion: no camera slot for peer %s", id)
			}
			continue
		}
		g.slotOf[id] = mid
		asks = append(asks, ask{g.guests[id], mid})
	}
	g.mu.Unlock()
	for _, a := range asks {
		if err := g.sig.getVideoFrom(a.e.sessionID, a.e.userID, a.e.name, strconv.Itoa(a.mid)); err != nil {
			logger.Debugf("dion: get video from %s: %v", a.e.sessionID, err)
			g.mu.Lock()
			delete(g.slotOf, a.e.sessionID)
			g.mu.Unlock()
		}
	}
}

// cameraOfLocked names the guest a camera answer is about: by its session id;
// an answer without one (an error frame carries no params) by the slot it
// names, else the oldest subscription the call has not confirmed.
func (g *generation) cameraOfLocked(r subscribeResult) string {
	if r.SessionID != "" {
		if _, has := g.slotOf[r.SessionID]; has {
			return r.SessionID
		}
		return ""
	}
	if r.Mid != "" {
		for id, m := range g.slotOf {
			if strconv.Itoa(m) == r.Mid {
				return id
			}
		}
	}
	for _, id := range g.order {
		if _, has := g.slotOf[id]; has && !g.camOK[id] {
			return id
		}
	}
	return ""
}

// onCameraResult records a confirmed camera subscription, or frees the slot of
// one the call refused and tries that guest again shortly, a bounded number
// of times.
func (g *generation) onCameraResult(r subscribeResult) {
	g.mu.Lock()
	id := g.cameraOfLocked(r)
	if id == "" {
		g.mu.Unlock()
		return
	}
	if r.Code == 0 {
		g.camOK[id] = true
		g.mu.Unlock()
		return
	}
	delete(g.slotOf, id)
	delete(g.camOK, id)
	g.failures[id]++
	again := g.failures[id] <= maxSlotRetries
	g.mu.Unlock()
	logger.Debugf("dion: camera of %s refused (%d)", id, r.Code)
	if again {
		time.AfterFunc(g.retry, func() {
			if g.alive() {
				g.placeGuests()
			}
		})
	}
}

// --- client: the screen share ----------------------------------------------

func (g *generation) clearSharerLocked() {
	g.sharer = guestEntry{}
	g.screenOK = false
}

func (g *generation) askScreenShare(sh guestEntry) {
	g.mu.Lock()
	g.lastTry = time.Now()
	g.mu.Unlock()
	if err := g.sig.getScreenShareFrom(sh.sessionID, sh.userID, strconv.Itoa(screenRecvMid)); err != nil {
		logger.Debugf("dion: get screen share from %s: %v", sh.sessionID, err)
	}
}

func (g *generation) onScreenResult(r subscribeResult) {
	g.mu.Lock()
	sh := g.sharer
	if sh.sessionID == "" || (r.SessionID != "" && r.SessionID != sh.sessionID) {
		g.mu.Unlock()
		return
	}
	if r.Code == 0 {
		g.screenOK = true
		g.okAt = time.Now()
		g.mu.Unlock()
		return
	}
	g.mu.Unlock()
	// 105: the server has not switched its screen share on yet; keepAsking
	// repeats the request whatever the code.
	if r.Code != screenNotOn {
		logger.Debugf("dion: screen share of %s refused (%d)", sh.sessionID, r.Code)
		return
	}
	g.try("speakers state", g.sig.speakersState)
}

// screenNotOn is DION's code for "Screen sharing not switched on".
const screenNotOn = 105

// --- stats ----------------------------------------------------------------

// reportStats is the web client's stats: a pc_ice_stat shortly after ICE, a
// client_stat every few seconds until the join ends.
func (g *generation) reportStats() {
	select {
	case <-g.ctx.Done():
		return
	case <-time.After(g.statDelay):
	}
	g.try("pc_ice_stat", g.sig.pcIceStat)
	g.sendReport()
	tick := time.NewTicker(g.statPeriod)
	defer tick.Stop()
	for {
		select {
		case <-g.ctx.Done():
			return
		case <-tick.C:
			g.sendReport()
		}
	}
}

func (g *generation) sendReport() {
	g.s.stats.Add(1)
	out := clientStatVideoOut{
		Mid: g.sendMid, Codec: codecVP8, IsEnabled: true, Framerate: statFPS, ScalabilityMode: "L1T1",
		Resolution: clientStatResolution{Width: 1280, Height: 720},
	}
	var rep clientStatReport
	rep.ReportTimeUnixMS = time.Now().UnixMilli()
	rep.Audio.In = clientStatAudioIn{Codec: "opus", IsEnabled: true, Mid: audioRecvMid}
	rep.Video.In = g.videoInStats()
	rep.Video.Out = out
	rep.Video.OutV2 = []clientStatVideoOut{out}
	g.try("client_stat", func() error { return g.sig.clientStat(rep) })
}

func (g *generation) videoInStats() []clientStatVideoIn {
	g.mu.Lock()
	defer g.mu.Unlock()
	in := func(mid int, session string) clientStatVideoIn {
		return clientStatVideoIn{
			Codec: codecVP8, IsEnabled: true, Mid: mid, Framerate: statFPS, SessionID: session,
			Resolution: clientStatResolution{Width: 1280, Height: 720},
		}
	}
	out := []clientStatVideoIn{}
	if g.server {
		for _, id := range g.order {
			if mid, ok := g.slotOf[id]; ok {
				out = append(out, in(mid, id))
			}
		}
		return out
	}
	if g.screenOK {
		out = append(out, in(screenRecvMid, g.sharer.sessionID))
	}
	return out
}

// --- the server's screen share ------------------------------------------------

// switchOn asks the call to show this join's screen share. The speakers poll
// and a refusal's retry both ask here and share one pace: two switch_on are
// never closer than a retry period, so refusals do not multiply the asking.
func (g *generation) switchOn() {
	g.mu.Lock()
	if !g.lastSwitch.IsZero() && time.Since(g.lastSwitch) < g.retry {
		g.mu.Unlock()
		return
	}
	g.lastSwitch = time.Now()
	g.mu.Unlock()
	g.try("screensharing_switch_on", g.sig.screenShareOn)
	g.try("screensharing_quality_change", func() error { return g.sig.screenShareQuality("good") })
}

// onSwitchResult takes a refusal of the screen share (another session may hold
// it) as a reason to ask again shortly.
func (g *generation) onSwitchResult(e screenSwitchResult) {
	if !g.server || e.Code == 0 {
		return
	}
	logger.Debugf("dion: screen share refused (%d)", e.Code)
	g.mu.Lock()
	g.screenSharing = false
	g.mu.Unlock()
	time.AfterFunc(g.retry, func() {
		if g.alive() {
			g.switchOn()
		}
	})
}

// leaveShare tells the call this server is going, so it can drop the session
// at once instead of listing it as a ghost; it never holds a rejoin up for
// more than leaveWait.
func (g *generation) leaveShare() {
	done := make(chan struct{})
	go func() {
		g.try("screensharing_switch_off", g.sig.screenShareOff)
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(leaveWait):
	}
}

// watchStall (client) drops a sharer whose video stopped arriving: after a
// server rejoin DION keeps the old session listed, and nothing else says it
// is gone.
func (g *generation) watchStall() {
	tick := time.NewTicker(max(g.stallAfter/4, time.Millisecond))
	defer tick.Stop()
	for {
		select {
		case <-g.ctx.Done():
			return
		case <-tick.C:
		}
		g.mu.Lock()
		// A marked sharer whose video is back was only paused: a ghost sends
		// none. Dropping the mark lets the next speakers answer subscribe it.
		last := g.rx.last()
		for id, at := range g.stale {
			if last.After(at) {
				logger.Infof("dion: video from %s is back", id)
				delete(g.stale, id)
			}
		}
		if g.screenOK {
			since := g.okAt
			if last := g.rx.last(); last.After(since) {
				since = last
			}
			if time.Since(since) > g.stallAfter {
				logger.Infof("dion: no video from %s for %s, looking for another sharer", g.sharer.sessionID, g.stallAfter)
				g.stale[g.sharer.sessionID] = time.Now()
				g.clearSharerLocked()
			}
		}
		g.mu.Unlock()
	}
}

// rxClock stamps the last RTP packet of the screen share's stream: the call
// also sends padding and probing streams that say nothing about the sharer.
type rxClock struct {
	mu sync.Mutex
	at time.Time
	// watched is the SSRCs whose packets count: the screen share's alone.
	watched map[uint32]bool
}

func newRxClock() *rxClock { return &rxClock{watched: map[uint32]bool{}} }

// watch makes the packets of ssrc count.
func (c *rxClock) watch(ssrc uint32) {
	c.mu.Lock()
	c.watched[ssrc] = true
	c.mu.Unlock()
}

func (c *rxClock) touch(ssrc uint32) {
	c.mu.Lock()
	if c.watched[ssrc] {
		c.at = time.Now()
	}
	c.mu.Unlock()
}

func (c *rxClock) last() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.at
}

type rxFactory struct{ clock *rxClock }

func (f rxFactory) NewInterceptor(string) (interceptor.Interceptor, error) {
	return &rxInterceptor{clock: f.clock}, nil
}

type rxInterceptor struct {
	interceptor.NoOp
	clock *rxClock
}

func (i *rxInterceptor) BindRemoteStream(
	info *interceptor.StreamInfo, reader interceptor.RTPReader,
) interceptor.RTPReader {
	if !strings.HasPrefix(info.MimeType, "video/") {
		return reader
	}
	ssrc := info.SSRC
	return interceptor.RTPReaderFunc(func(b []byte, a interceptor.Attributes) (int, interceptor.Attributes, error) {
		n, attrs, err := reader.Read(b, a)
		if err == nil {
			i.clock.touch(ssrc)
		}
		return n, attrs, err //nolint:wrapcheck // the interceptor chain's own reader
	})
}
