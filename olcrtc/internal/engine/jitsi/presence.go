package jitsi

import "time"

// ai-generated: whole file (Kontur Talk engine, Task 8).

const (
	// presencePoll is how often a client looks for its server in the room.
	presencePoll = time.Second
	// presenceGoneAfter is how many polls in a row the server must be
	// missing before the client takes it for gone.
	presenceGoneAfter = 2
)

// occupantList is the endpoints in the room: the test stub when one is set,
// else the live session's. False when there is no live session to ask.
func (s *Session) occupantList() ([]string, bool) {
	if s.occupants != nil {
		return s.occupants(), true
	}
	jSess := s.jSess.Load()
	if jSess == nil || jSess.Conn == nil {
		return nil, false
	}
	return jSess.Endpoints(), true
}

// watchPeerPresence rejoins as soon as the latched server has left the room,
// instead of waiting for a liveness timeout: a server that restarts comes
// back as a new participant. It acts for a client only (a server has no
// single peer), and for plain and Talk sessions alike; it puts nothing on
// the wire.
//
// The latch is cleared when the leave is taken, so one leave asks once.
func (s *Session) watchPeerPresence() {
	if s.onPeerData != nil {
		return
	}
	every := s.presenceEvery
	if every <= 0 {
		every = presencePoll
	}
	ticker := time.NewTicker(every)
	defer ticker.Stop()
	absent := 0
	for {
		select {
		case <-s.done:
			return
		case <-ticker.C:
		}
		if !s.serverMissing() {
			absent = 0
			continue
		}
		absent++
		if absent < presenceGoneAfter {
			continue
		}
		absent = 0
		s.peerEndpoint.Store(nil)
		s.requestReconnect("the peer left the room")
	}
}

// serverMissing reports whether the room, as it can be read now, lacks the
// latched server after having named it. A poll that cannot tell (no bridge,
// no latch, no live session, a latch the list has not named yet) says no.
//
// "Named since it was latched" is kept as the identity of the latch's
// pointer: every writer of peerEndpoint stores a new pointer or nil, so a
// cleared, moved or renewed latch is unseen by construction.
func (s *Session) serverMissing() bool {
	if !s.bridgeReady.Load() {
		return false
	}
	latched := s.peerEndpoint.Load()
	if latched == nil {
		return false
	}
	occupants, ok := s.occupantList()
	if !ok {
		return false
	}
	for _, endpoint := range occupants {
		if endpointName(endpoint) == *latched {
			s.peerEndpointListed.Store(latched)
			return false
		}
	}
	// The library keeps an occupant only when its address starts with the
	// room's name exactly as the session holds it, and a server answers with
	// the name lower-cased: for some rooms the list never names anybody. An
	// absence therefore counts only for a latch the list has named.
	return s.peerEndpointListed.Load() == latched
}
