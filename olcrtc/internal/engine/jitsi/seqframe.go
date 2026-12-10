package jitsi

import (
	"bytes"
	"encoding/binary"
	"errors"
	"time"

	"github.com/openlibrecommunity/olcrtc/internal/logger"
)

// ai-generated: the whole file (Kontur Talk engine, Task 6).
//
// Kontur Talk's relay drops a message now and then (two or three 16 KiB
// messages in a run at a window of 512 KiB), and nothing above the bridge
// repairs one: smux sees a stream with a hole in it and carries on, so a
// download ends short or damaged without anyone being told. A Talk session
// therefore numbers its data frames, and a receiver that sees a number
// missing ends the session cleanly instead (a client reconnects; a server
// tells that one client to).
//
// The frame, big-endian:
//
//	offset 0   4 bytes  magic 'O' 'L' 'R' '2'
//	offset 4   4 bytes  sender epoch      (as OLR1)
//	offset 8   4 bytes  receiver epoch    (as OLR1; 0 = not yet known)
//	offset 12  1 byte   kind: 0 data, 1 reset
//	offset 13  4 bytes  sequence number: 0 = unsequenced; else 1, 2, ... 0xFFFFFFFF, then 1
//	offset 17  body     data: the tunnel's bytes (may be empty); reset: empty
//
// A plain jitsi session keeps OLR1 byte for byte, and drops OLR2 as it drops
// any magic it does not know.
//
// Wire rules, which the layout does not show (testdata/ktalk_frames.json
// states them again for the phone's client, and a test replays every row):
//
//   - Numbering. A sender keeps a lane per destination (a client has one): the
//     last number used under one pair of epochs. A data frame takes its number
//     when it goes on the bridge, never when queued; a frame dropped as stale
//     takes none, and a send that fails has spent its number. A lane restarts
//     at 1 when either epoch of the pair (sender or receiver) written in the
//     frame differs from the last. When the local epoch changes (a reconnect,
//     startLocalEpoch) every lane AND every stream is dropped; a server drops
//     a peer's lane with its queue. ResetPeer changes no epoch and so keeps
//     lanes and streams.
//   - An idle lane. A server drops a peer's lane, with that peer's queue, once
//     the queue has gone peerQueueIdle (one minute) untouched. The clock is the
//     server's own SendTo to that peer (a data frame, an empty one, a smux
//     ping; nothing the peer sends, and no broadcast, keepalive or window
//     frame moves it), and the drop happens at the first pass of the server's
//     sender after the minute, which any send to any peer starts. The next
//     frame to that peer is numbered 1 under the same pair of epochs, which a
//     receiver that kept its stream reads as a gap (a client reconnects). To
//     never meet it a server must send that peer something numbered or not at
//     least once a minute; the Go server's smux pings every client every 10 s
//     (KeepAliveInterval), so its lanes are never idle. An implementation
//     that cannot promise that must start a new sender epoch instead.
//   - Size. A frame is at most bridgeMaxMessageSize (16384) bytes, so a body is
//     at most 16367; the stream table holds maxPeerEpochs (256) streams.
//   - Order on receive. A frame that is no valid OLR2 frame is dropped; a reset
//     is read next, before the epoch rules; a data frame goes through the
//     epoch rules of OLR1 (parseEpochFrame, acceptEpochFrame), and only a frame
//     they accept is admitted by number. A frame they drop touches no stream
//     and is never a gap: the stale frames a client meets after its own
//     reconnect would otherwise make a gap and a second reconnect.
//   - Unsequenced frames. Empty data frames (the epoch announce), keepalives
//     (which carry the known peer epoch, and go out in the legacy envelope
//     BridgeSendRaw writes) and, in peer mode, a frame to an endpoint whose
//     epoch is not known yet (receiver epoch 0) carry sequence 0. A client's
//     frames before it learns the server's epoch are numbered, under receiver
//     epoch 0.
//   - Admission. Sequence 0 is delivered and touches no stream. A stream is
//     keyed by the sending endpoint and holds (sender epoch, receiver epoch,
//     last). A frame under another pair starts a new stream, which must begin
//     at 1 when its receiver epoch is not 0 and may begin anywhere when it is;
//     otherwise only last + 1 (with the wrap) is delivered, so a duplicate is
//     a gap. The table holds maxPeerEpochs streams, the one unseen longest
//     going first.
//   - A gap on a client delivers nothing more from that stream and asks for a
//     reconnect. A gap on a server breaks that endpoint's stream: its frames
//     are dropped until it sends under a new sender epoch, the server sends it
//     a reset, and goes on.
//   - The reset. Sender epoch is the server's, receiver epoch is the sender
//     epoch of the frame it answers, sequence is the last number accepted from
//     that endpoint (0 when none was). The first goes out at the gap and does
//     not count toward the rate: the first numbered frame that arrives on the
//     broken stream after it is answered at once, and after that a reset is
//     repeated at most once a second per endpoint (counted from the last
//     repeat), because the bridge may lose a reset, and one may reach a client
//     before it knows the server's epoch and be ignored. A receiver must not
//     rely on any one reset arriving. A gap on a frame with an empty endpoint
//     name sends no reset.
//   - Acting on a reset. Only a client does, only from its confirmed peer
//     (sender epoch = peerEpoch, receiver epoch = its own) and, when an
//     endpoint is latched for the peer, only from that endpoint, by asking for
//     a reconnect, which merges with one already queued. The endpoint is
//     latched when the client admits a data frame (an empty one too) from its
//     confirmed peer; until then a reset from any endpoint is taken.

const (
	// seqHeaderLen is the header of a sequenced frame.
	seqHeaderLen = 17
	// plainHeaderLen is the header of an OLR1 frame: magic and two epochs.
	plainHeaderLen = 12

	seqKindData  byte = 0
	seqKindReset byte = 1

	// FrameGapLog is the heart of the line a session logs when a frame went
	// missing on the relay, which the gate reads.
	FrameGapLog = "a frame went missing on the relay"

	clientGapLine = "jitsi bridge: " + FrameGapLog + " - starting over"
	serverGapLine = "jitsi bridge: " + FrameGapLog + " from a peer - it is told to start over"
)

var bridgeSeqMagic = [4]byte{'O', 'L', 'R', '2'} //nolint:gochecknoglobals // wire protocol constant

// errSeqFrameKind refuses to encode a frame the parser would refuse.
var errSeqFrameKind = errors.New("jitsi: sequenced frame of an unknown kind, or a reset with a body")

// seqFrame is a sequenced frame, decoded.
type seqFrame struct {
	kind          byte
	senderEpoch   uint32
	receiverEpoch uint32
	seq           uint32
	body          []byte
}

// encodeSeqFrame lays f out; a body past the bridge's message size is
// ErrSendTooLarge.
func encodeSeqFrame(f seqFrame) ([]byte, error) {
	if len(f.body)+seqHeaderLen > bridgeMaxMessageSize {
		return nil, ErrSendTooLarge
	}
	if f.kind > seqKindReset || (f.kind == seqKindReset && len(f.body) != 0) {
		return nil, errSeqFrameKind
	}
	b := make([]byte, seqHeaderLen+len(f.body))
	copy(b, bridgeSeqMagic[:])
	binary.BigEndian.PutUint32(b[4:8], f.senderEpoch)
	binary.BigEndian.PutUint32(b[8:12], f.receiverEpoch)
	b[12] = f.kind
	binary.BigEndian.PutUint32(b[13:17], f.seq)
	copy(b[seqHeaderLen:], f.body)
	return b, nil
}

// parseSeqFrame reads a sequenced frame: false for fewer than 17 bytes,
// another magic, a kind other than 0 or 1, or a reset with a body. The body
// aliases b.
func parseSeqFrame(b []byte) (seqFrame, bool) {
	if len(b) < seqHeaderLen || !bytes.Equal(b[:4], bridgeSeqMagic[:]) {
		return seqFrame{}, false
	}
	f := seqFrame{
		kind:          b[12],
		senderEpoch:   binary.BigEndian.Uint32(b[4:8]),
		receiverEpoch: binary.BigEndian.Uint32(b[8:12]),
		seq:           binary.BigEndian.Uint32(b[13:17]),
		body:          b[seqHeaderLen:],
	}
	if f.kind > seqKindReset || (f.kind == seqKindReset && len(f.body) != 0) {
		return seqFrame{}, false
	}
	return f, true
}

// nextSeq is the number after prev: 1, 2, ... 0xFFFFFFFF, then 1 again. 0 is
// never a number of a frame.
func nextSeq(prev uint32) uint32 {
	if prev == 0xFFFFFFFF {
		return 1
	}
	return prev + 1
}

// seqLane is the numbering toward one destination: the last number used
// under one (sender, receiver) epoch pair.
type seqLane struct {
	sender, receiver, last uint32
}

// seqStream is what a receiver knows of one sending endpoint: the epoch pair
// its frames came under and the last number it accepted. A broken stream
// drops its frames until the endpoint sends under another sender epoch.
type seqStream struct {
	sender, receiver, last uint32
	broken                 bool
	seen                   uint64
	// resetAt is when a server last repeated its reset to this endpoint.
	resetAt time.Time
}

// resetRepeatEvery is the least time between two repeats of a reset to one
// endpoint.
const resetRepeatEvery = time.Second

// dataMagic is the magic of the data frames this session speaks.
func (s *Session) dataMagic() [4]byte {
	if s.sequenced {
		return bridgeSeqMagic
	}
	return bridgeMagic
}

// frameHeaderLen is the header of the data frames this session speaks.
func (s *Session) frameHeaderLen() int {
	if s.sequenced {
		return seqHeaderLen
	}
	return plainHeaderLen
}

// stampSeq numbers a data frame as it goes on the bridge, in place. Only
// sendLoop calls it, after the waits and the last staleness check, so a frame
// dropped as stale takes no number and a send that then fails has spent one.
// An empty frame (the epoch announce) and a frame to a peer-mode destination
// whose epoch is not known yet stay unsequenced; so do the keepalives, which
// never come here.
func (s *Session) stampSeq(to string, frame []byte) {
	if !s.sequenced || len(frame) <= seqHeaderLen || !bytes.Equal(frame[:4], bridgeSeqMagic[:]) ||
		frame[12] != seqKindData {
		return
	}
	sender := binary.BigEndian.Uint32(frame[4:8])
	receiver := binary.BigEndian.Uint32(frame[8:12])
	if receiver == 0 && s.onPeerData != nil {
		return
	}
	key := s.relayKey(to)
	s.seqMu.Lock()
	lane := s.seqOut[key]
	if lane == nil {
		lane = &seqLane{}
		s.seqOut[key] = lane
	}
	if lane.sender != sender || lane.receiver != receiver {
		*lane = seqLane{sender: sender, receiver: receiver}
	}
	lane.last = nextSeq(lane.last)
	binary.BigEndian.PutUint32(frame[13:17], lane.last)
	s.seqMu.Unlock()
}

// readSeqFrame reads the sequencing of a payload that carries the session's
// data magic. A plain session has none (the zero frame, which nothing reads).
// It reports false for a frame that is no data frame: a malformed one, or a
// reset, which it acts on here.
func (s *Session) readSeqFrame(from string, payload []byte) (seqFrame, bool) {
	if !s.sequenced {
		return seqFrame{}, true
	}
	sf, ok := parseSeqFrame(payload)
	if !ok {
		return seqFrame{}, false
	}
	if sf.kind == seqKindReset {
		s.handleResetFrame(from, sf)
		return seqFrame{}, false
	}
	return sf, true
}

// seqAcceptable says whether a numbered frame is the next of the stream st (nil
// for none), and whether it starts a new stream.
func seqAcceptable(st *seqStream, f seqFrame) (bool, bool) {
	fresh := st == nil || st.sender != f.senderEpoch || st.receiver != f.receiverEpoch
	if fresh {
		// The receiver was there for every frame addressed to it, so such a
		// stream starts at 1; one sent before the sender knew us may begin
		// anywhere.
		return true, f.receiverEpoch == 0 || f.seq == 1
	}
	return false, f.seq == nextSeq(st.last)
}

// admitSeq decides whether a frame the epoch rules accepted is delivered,
// and answers a gap: a client asks for a reconnect, a server marks that
// endpoint's stream broken and tells it to start over. A frame without a
// number is delivered and touches no stream.
func (s *Session) admitSeq(from string, f seqFrame) bool {
	if f.seq == 0 {
		return true
	}
	s.seqMu.Lock()
	st := s.seqIn[from]
	if st != nil && st.broken && st.sender == f.senderEpoch {
		// A frame on a broken stream: a server says again that the endpoint
		// must start over, since the first reset may have been lost, or may
		// have reached a client that did not yet know our epoch.
		repeat := s.onPeerData != nil && from != "" && s.resetDueLocked(st)
		last := st.last
		s.seqMu.Unlock()
		if repeat {
			s.sendResetFrame(from, f.senderEpoch, last)
		}
		return false
	}
	fresh, ok := seqAcceptable(st, f)
	if st == nil {
		s.forgetOldestStreamLocked()
		st = &seqStream{}
		s.seqIn[from] = st
	}
	if fresh {
		*st = seqStream{sender: f.senderEpoch, receiver: f.receiverEpoch}
	}
	s.seqTick++
	st.seen = s.seqTick
	if ok {
		st.last = f.seq
	} else {
		st.broken = true
	}
	last := st.last
	s.seqMu.Unlock()
	if !ok {
		s.answerGap(from, f.senderEpoch, last)
	}
	return ok
}

// resetDueLocked reports whether a reset may be repeated to the endpoint of
// st now, and counts it if so.
func (s *Session) resetDueLocked(st *seqStream) bool {
	now := time.Now()
	if s.seqNow != nil {
		now = s.seqNow()
	}
	if !st.resetAt.IsZero() && now.Before(st.resetAt.Add(resetRepeatEvery)) {
		return false
	}
	st.resetAt = now
	return true
}

// forgetOldestStreamLocked keeps the stream table at maxPeerEpochs: the
// stream unseen longest goes first. The endpoint name is the sender's own
// word, so without a cap any room participant could grow the table.
func (s *Session) forgetOldestStreamLocked() {
	if len(s.seqIn) < maxPeerEpochs {
		return
	}
	oldest, found := "", false
	var oldestSeen uint64
	for id, st := range s.seqIn {
		if !found || st.seen < oldestSeen {
			oldest, oldestSeen, found = id, st.seen, true
		}
	}
	if found {
		delete(s.seqIn, oldest)
	}
}

func (s *Session) answerGap(from string, senderEpoch, last uint32) {
	if s.onPeerData == nil {
		logger.Warnf(clientGapLine)
		s.requestReconnect("sequence gap")
		return
	}
	logger.Warnf(serverGapLine)
	if from != "" {
		s.sendResetFrame(from, senderEpoch, last)
	}
}

// sendResetFrame tells endpoint to that frames of its sender epoch
// receiverEpoch were lost after number last. It never waits: a lost reset
// leaves the stream broken, which a liveness timeout ends.
func (s *Session) sendResetFrame(to string, receiverEpoch, last uint32) {
	frame, err := encodeSeqFrame(seqFrame{
		kind: seqKindReset, senderEpoch: s.localEpoch.Load(), receiverEpoch: receiverEpoch, seq: last,
	})
	if err != nil {
		return
	}
	if s.sendHook != nil {
		err = s.sendHook(to, frame)
	} else if jSess := s.jSess.Load(); jSess != nil {
		err = trySendEndpointRaw(jSess, to, frame)
	}
	if err != nil && !s.closed.Load() {
		logger.Debugf("jitsi bridge reset frame: %v", s.withhold(err))
	}
}

// handleResetFrame acts on a reset: only a single-peer session does, only
// from its confirmed peer (and the endpoint latched for it), and only one
// naming its own epoch. It starts the session over.
func (s *Session) handleResetFrame(from string, f seqFrame) {
	if s.onPeerData != nil {
		return
	}
	peer := s.peerEpoch.Load()
	if peer == 0 || f.senderEpoch != peer || f.receiverEpoch != s.localEpoch.Load() {
		return
	}
	if ep := s.peerEndpoint.Load(); ep != nil && *ep != from {
		return
	}
	s.requestReconnect("the peer reported a sequence gap")
}

// startLocalEpoch takes a new local epoch, and with it forgets every lane
// and stream: this is the one place the numbering starts over, since only a
// new epoch makes the old numbers mean nothing (ResetPeer changes none).
func (s *Session) startLocalEpoch(epoch uint32) {
	s.localEpoch.Store(epoch)
	s.resetSeq()
}

// resetSeq forgets every lane and stream: the local epoch changed, and the
// numbers of the old one mean nothing to the frames after.
func (s *Session) resetSeq() {
	s.seqMu.Lock()
	clear(s.seqOut)
	clear(s.seqIn)
	s.seqMu.Unlock()
}

// dropSeqLane forgets the numbering toward a peer whose queue was reaped.
func (s *Session) dropSeqLane(peerID string) {
	s.seqMu.Lock()
	delete(s.seqOut, peerID)
	s.seqMu.Unlock()
}
