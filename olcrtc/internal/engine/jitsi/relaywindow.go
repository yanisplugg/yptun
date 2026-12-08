package jitsi

import (
	"bytes"
	"encoding/binary"
	"time"

	"github.com/openlibrecommunity/olcrtc/internal/logger"
	"github.com/openlibrecommunity/olcrtc/internal/relaywin"
	"github.com/openlibrecommunity/olcrtc/internal/testhooks"
)

// ai-generated: the whole file (an end-to-end window over the JVB relay,
// olcrtc#15).
//
// The JVB relays an EndpointMessage from one endpoint to another without ever
// pushing back on the sender: it reads the sender's association as fast as
// frames arrive (its advertised window stays at 4.5 MB) and queues them for
// the receiver in its SCTP send buffer toward that receiver, about 2 MB
// (dcsctp's default). A message that does not fit is dropped. Measured on a
// live bridge: a receiver that stopped reading for 8 s lost 224 consecutive
// 12 KiB frames once ~2 MB were queued for it, while the sender's own backlog
// never rose above its high-water mark. A dropped message is a lost smux
// frame, and nothing above repairs one: the stream it belonged to ends short.
//
// Nothing above bounded that queue either. bridgeBacklogHighWater bounds what
// waits in the sender's own association, and smux's windows are per stream: a
// phone advertises 512 KiB a stream, so six downloads may have 3 MiB in
// flight, 4 MB of base64 at the JVB. When the receiver's leg slows (loss on
// its downlink, a retransmission timeout) the excess over 2 MB is dropped,
// frames of every stream at once. That is how six parallel pulls through a
// GitHub runner all ended short while one pull never did.
//
// So a sender bounds what it has handed the bridge for one destination and
// the destination has not yet taken off the relay: relayWindow bytes. It
// follows its frames with a mark that carries how many bytes it has sent to
// that destination, and the destination echoes the mark as soon as its
// receive loop reaches it. The channel is ordered end to end, so an echo
// means every frame before the mark has left the relay and been handed up;
// what is in flight is what was sent less the last mark echoed. The count is
// the sender's own, so a frame lost anyway cannot skew it: the next echo
// covers it.
//
// Marks and echoes travel under their own magic, which a build without the
// window drops unread. The window therefore only holds a sender back once an
// echo has come from that destination: an older peer is sent to as before.
//
// An echo moves a window only when it can answer one of that window's marks:
// it comes from the endpoint the window is kept for, under the epoch its
// frames go to, with a count past the last echo and within what was sent.
// Anyone in the room can learn both epochs, but not send under another
// endpoint's name: the JVB fills in the sender. Counts never start over: a
// window opened after a reset or a reap starts at the session's count, past
// every mark sent before, so a late echo of one is out of its range.

const (
	// relayWindow is the most that may be in flight to one destination,
	// where the leg is fast enough to carry it (relayHorizon): 192 KiB of
	// frames, ~260 KB of EndpointMessage JSON at the JVB (base64 and the
	// wrapper), far under the ~2 MB it holds for one receiver.
	//
	// It was 512 KiB, and before that 1 MiB. Measured on Kontur Talk's relay,
	// which drops a message sooner than the JVB's buffer would: with 512 KiB
	// in flight the bridge dropped two or three 16 KiB messages in 6 of 8
	// runs; with 128, 224 and 320 KiB, none in 14. A smaller window costs
	// nothing on a path that works (192 KiB a round trip is ~3.9 Mbit/s at
	// 0.4 s), and on a slow leg the size follows the leg, see relayHorizon.
	relayWindow = 192 << 10
	// relayMarkEvery keeps the sender's view within an eighth of the window
	// of the truth, for one ~100-byte message a mark.
	relayMarkEvery = relayWindow / 8
	// relayHorizon sizes each destination's window for its leg
	// (internal/relaywin): 3 s of the best rate the leg has shown lately may
	// be in flight, no less than relayMinWindow and no more than relayWindow.
	// A new window starts at 64 KiB until its leg is measured.
	relayHorizon   = 3 * time.Second
	relayMinWindow = relaywin.DefaultMinWindow
	// relayProbeAfter: a sender held this long since its last mark marks
	// again, which is what repairs a lost mark or echo. Until a destination
	// has echoed, its frames are marked at least this often too, so a peer
	// that speaks the window turns it on within a second of traffic.
	relayProbeAfter = time.Second
	// relayDeadAfter: a destination that has held the sender this long
	// without echoing is gone (liveness tears a session down in 15 s), and
	// its window is turned off so what waits for it drains as it used to.
	relayDeadAfter = 30 * time.Second
	// relayRetry is how often a sender its window holds looks again, for
	// probes and the dead check; an echo or a reset wakes it at once anyway.
	relayRetry = relayProbeAfter / 4

	windowMark byte = 1
	windowEcho byte = 2
	// windowFrameLen: magic, kind, sender epoch, receiver epoch, counter.
	windowFrameLen = 4 + 1 + 4 + 4 + 8
)

var bridgeWindowMagic = [4]byte{'O', 'L', 'W', '1'} //nolint:gochecknoglobals // wire protocol constant

// windowFrame is a mark or an echo. The epochs route it like a data frame;
// counter is the sender's byte count at the mark, which an echo returns.
type windowFrame struct {
	kind          byte
	senderEpoch   uint32
	receiverEpoch uint32
	counter       uint64
}

func (f windowFrame) encode() []byte {
	b := make([]byte, windowFrameLen)
	copy(b, bridgeWindowMagic[:])
	b[4] = f.kind
	binary.BigEndian.PutUint32(b[5:9], f.senderEpoch)
	binary.BigEndian.PutUint32(b[9:13], f.receiverEpoch)
	binary.BigEndian.PutUint64(b[13:], f.counter)
	return b
}

func parseWindowFrame(payload []byte) (windowFrame, bool) {
	if len(payload) != windowFrameLen || !bytes.Equal(payload[:4], bridgeWindowMagic[:]) {
		return windowFrame{}, false
	}
	return windowFrame{
		kind:          payload[4],
		senderEpoch:   binary.BigEndian.Uint32(payload[5:9]),
		receiverEpoch: binary.BigEndian.Uint32(payload[9:13]),
		counter:       binary.BigEndian.Uint64(payload[13:]),
	}, true
}

// defaultRelayTiming is the window's pace in the engine; a test shortens it
// through Session.relayTiming and Session.relayWins.
func defaultRelayTiming() relaywin.Timing {
	return relaywin.Timing{
		Window:     relayWindow,
		MarkEvery:  relayMarkEvery,
		ProbeAfter: relayProbeAfter,
		DeadAfter:  relayDeadAfter,
		Retry:      relayRetry,
		Horizon:    relayHorizon,
		MinWindow:  relayMinWindow,
	}
}

// sessionRelayTiming is the timing a new session's windows take: the
// engine's, unless the test hook names a fixed window, which brings the old
// unsized window back (Horizon 0) for the live A/B.
func sessionRelayTiming() relaywin.Timing {
	t := defaultRelayTiming()
	if fixed := testhooks.RelayWindowFixed(); fixed > 0 {
		t.Window, t.MarkEvery, t.Horizon = fixed, fixed/8, 0
	}
	return t
}

// relayKey names the window a frame to peerID counts against: that peer's
// in peer mode, the one peer's otherwise.
func (s *Session) relayKey(peerID string) string {
	if s.onPeerData == nil {
		return ""
	}
	return peerID
}

// relayRoom reports whether a frame to peerID may go now. A held window that
// is due a probe hands back the count to mark, with probe true.
func (s *Session) relayRoom(peerID string, now time.Time) (bool, uint64, bool) {
	ok, probe, counter := s.relayWins.Room(s.relayKey(peerID), now)
	return ok, counter, probe
}

// relayReady is relayRoom that sends the probe it asks for.
func (s *Session) relayReady(peerID string) bool {
	ok, counter, probe := s.relayRoom(peerID, time.Now())
	if probe {
		s.sendWindowFrame(peerID, windowMark, s.peerEpochFor(peerID), counter)
	}
	return ok
}

// waitRelayRoom holds the sender while the window toward peerID is full. It
// looks again when an echo or a reset wakes it, and once a retry interval
// otherwise, for the probe and the dead check. Returns false when the session
// closes or a reconnect makes the frame stale meanwhile.
//
// The wake is taken before the window is asked, so an echo between the two
// closes the channel the sender then waits on.
func (s *Session) waitRelayRoom(peerID string, frame []byte) bool {
	key := s.relayKey(peerID)
	for {
		wake := s.relayWins.Wake(key)
		if s.relayReady(peerID) {
			return true
		}
		timer := time.NewTimer(s.relayWins.Timing().Retry)
		select {
		case <-s.done:
			timer.Stop()
			return false
		case <-wake:
		case <-timer.C:
		}
		timer.Stop()
		if !s.outboundFrameCurrent(frame) {
			return false
		}
	}
}

// relaySent counts a frame that went on the bridge toward peerID and marks
// the window when a mark is due: every mark interval of the window's size,
// and once a probe interval while the destination has not echoed yet.
func (s *Session) relaySent(peerID string, n int) {
	if due, counter := s.relayWins.Sent(s.relayKey(peerID), n, time.Now()); due {
		s.sendWindowFrame(peerID, windowMark, s.peerEpochFor(peerID), counter)
	}
}

// sendWindowFrame puts a mark or an echo on the bridge without waiting: the
// receive loop sends echoes, and a lost one costs a probe, not a stall. A
// mark to a peer whose epoch is not known yet is not sent at all: only a mark
// addressed to its epoch is echoed.
func (s *Session) sendWindowFrame(to string, kind byte, receiverEpoch uint32, counter uint64) {
	if receiverEpoch == 0 {
		return
	}
	frame := windowFrame{kind: kind, senderEpoch: s.localEpoch.Load(), receiverEpoch: receiverEpoch, counter: counter}
	var err error
	if s.sendHook != nil {
		err = s.sendHook(to, frame.encode())
	} else if jSess := s.jSess.Load(); jSess != nil {
		err = trySendEndpointRaw(jSess, to, frame.encode())
	}
	if err != nil && !s.closed.Load() {
		logger.Debugf("jitsi bridge window frame: %v", s.withhold(err))
	}
}

// handleWindowFrame takes a mark or an echo off the receive path and reports
// whether payload was one, so the caller does not read it as data. Only what
// is addressed to this session's epoch counts.
func (s *Session) handleWindowFrame(from string, payload []byte) bool {
	f, ok := parseWindowFrame(payload)
	if !ok {
		return false
	}
	local := s.localEpoch.Load()
	if f.receiverEpoch != local || f.senderEpoch == 0 || f.senderEpoch == local {
		return true
	}
	switch f.kind {
	case windowMark:
		// Every frame the peer sent before the mark has been handed up by
		// now: this loop delivers in order and onData returns first.
		s.sendWindowFrame(from, windowEcho, f.senderEpoch, f.counter)
	case windowEcho:
		s.applyEcho(from, f)
	}
	return true
}

// applyEcho moves the window toward from on and wakes a sender it held. An
// echo counts only from the endpoint and the epoch this session sends that
// peer's frames to, and only for a count past the last echo and within what
// was sent: one from before a reset or a reap, or behind a later echo, moves
// nothing.
func (s *Session) applyEcho(from string, f windowFrame) {
	if f.senderEpoch != s.echoerEpoch(from) {
		return
	}
	moved, turnedOn := s.relayWins.ApplyEchoAt(s.relayKey(from), f.counter, time.Now())
	if !moved {
		return
	}
	if turnedOn {
		logger.Debugf("jitsi bridge: %q echoes marks - relay window on", from)
	}
	s.wakePeerSender()
}

// echoerEpoch is the epoch an echo from endpoint from must carry: the one
// that peer's frames come under in peer mode. Otherwise it is the confirmed
// peer's, and only from the endpoint latched for that peer: an echo from
// anyone else carries no epoch that counts.
func (s *Session) echoerEpoch(from string) uint32 {
	if s.onPeerData == nil {
		if ep := s.peerEndpoint.Load(); ep == nil || *ep != from {
			return 0
		}
		return s.peerEpoch.Load()
	}
	s.peerEpochMu.Lock()
	defer s.peerEpochMu.Unlock()
	return s.peerEpochs[from]
}

// resetRelayWindows forgets every window: this session or its peer starts
// over, and a count from before means nothing to the frames after. The
// session's count goes on, see relaywin. A sender held by a window that is
// gone now is woken, and so is sendLoop for the peer queues.
func (s *Session) resetRelayWindows() {
	s.relayWins.ResetAll()
	s.wakePeerSender()
}
