package jitsi

import (
	"bytes"
	"encoding/hex"
	"encoding/json"
	"flag"
	"os"
	"testing"
	"time"
)

// outcomeNone is a vector case in which no frame is refused and no stream is reset.
const outcomeNone = "none"

// ai-generated: the whole file (Kontur Talk engine, Task 6, fix round 1).
//
// The vectors are the wire's only contract for a second implementation (the
// phone's client): one Go table below is written to testdata/ktalk_frames.json
// and checked in, and the test replays every row of the checked-in file
// through the real session code, so neither the file nor the code can drift.
// Every value is made up.

var writeKtalkVectors = flag.Bool("olcrtc.write-ktalk-vectors", false,
	"write testdata/ktalk_frames.json from the table instead of checking it")

const vectorFile = "testdata/ktalk_frames.json"

// vectorFrame is a valid frame and its fields.
type vectorFrame struct {
	Name          string `json:"name"`
	Hex           string `json:"hex"`
	Kind          byte   `json:"kind"`
	SenderEpoch   uint32 `json:"sender_epoch"`
	ReceiverEpoch uint32 `json:"receiver_epoch"`
	Seq           uint32 `json:"seq"`
	BodyHex       string `json:"body_hex"`
}

// invalidFrame is bytes a receiver must refuse, and why.
type invalidFrame struct {
	Name  string `json:"name"`
	Hex   string `json:"hex"`
	Error string `json:"error"`
}

// vectorStream is what one receiver does with the frames of one sending
// endpoint, in order. peer_epoch is the confirmed peer of a client;
// latched_endpoint is the endpoint a client had latched for its peer before
// the first frame.
type vectorStream struct {
	Name            string   `json:"name"`
	Role            string   `json:"role"`
	Endpoint        string   `json:"endpoint"`
	LocalEpoch      uint32   `json:"local_epoch"`
	PeerEpoch       uint32   `json:"peer_epoch,omitempty"`
	LatchedEndpoint string   `json:"latched_endpoint,omitempty"`
	Frames          []string `json:"frames"`
	Delivered       []string `json:"delivered"`
	Outcome         string   `json:"outcome"`
	Resets          []string `json:"resets,omitempty"`
}

// senderStep is one step of a sender scenario. Fields a step does not use are
// absent; one it uses is always there, an empty body as "".
type senderStep struct {
	Op        string  `json:"op"`
	To        *string `json:"to,omitempty"`
	PeerEpoch *uint32 `json:"peer_epoch,omitempty"`
	BodyHex   *string `json:"body_hex,omitempty"`
	Epoch     *uint32 `json:"epoch,omitempty"`
	Value     *uint32 `json:"value,omitempty"`
	Frame     string  `json:"frame,omitempty"`
}

type vectorSender struct {
	Name       string       `json:"name"`
	Role       string       `json:"role"`
	LocalEpoch uint32       `json:"local_epoch"`
	Steps      []senderStep `json:"steps"`
}

type vectors struct {
	Schema        int            `json:"schema"`
	Layout        string         `json:"layout"`
	Notes         []string       `json:"notes"`
	Frames        []vectorFrame  `json:"frames"`
	InvalidFrames []invalidFrame `json:"invalid_frames"`
	Streams       []vectorStream `json:"streams"`
	Senders       []vectorSender `json:"senders"`
}

func mustFrame(f seqFrame) string {
	b, err := encodeSeqFrame(f)
	if err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}

func validVector(name string, f seqFrame) vectorFrame {
	return vectorFrame{
		Name: name, Hex: mustFrame(f), Kind: f.kind,
		SenderEpoch: f.senderEpoch, ReceiverEpoch: f.receiverEpoch, Seq: f.seq, BodyHex: hex.EncodeToString(f.body),
	}
}

func hexOf(b ...byte) string { return hex.EncodeToString(b) }

func ptr[T any](v T) *T { return &v }

// The frames of the stream entries. Bodies are one byte.
func dataTo(sender, receiver, seq uint32, body byte) string {
	return mustFrame(seqFrame{senderEpoch: sender, receiverEpoch: receiver, seq: seq, body: []byte{body}})
}

func resetHex(sender, receiver, seq uint32) string {
	return mustFrame(seqFrame{kind: seqKindReset, senderEpoch: sender, receiverEpoch: receiver, seq: seq})
}

// The sender steps.
func sendStep(to *string, peer uint32, body string, frame seqFrame) senderStep {
	return senderStep{Op: "send", To: to, PeerEpoch: ptr(peer), BodyHex: ptr(body), Frame: mustFrame(frame)}
}

// broadcastStep is a server's frame to the room: no destination epoch.
func broadcastStep(body string, frame seqFrame) senderStep {
	return senderStep{Op: "send", To: ptr(""), BodyHex: ptr(body), Frame: mustFrame(frame)}
}

func keepaliveStep(peer uint32, frame seqFrame) senderStep {
	return senderStep{Op: "keepalive", PeerEpoch: ptr(peer), Frame: mustFrame(frame)}
}

func ktalkNotes() []string {
	return []string{
		"Everything is big-endian. Window frames (magic OLW1) are the same in both frame modes and are not part of these vectors.",
		"A sequenced session sends only OLR2 and drops OLR1; a plain session drops OLR2. A frame in invalid_frames is dropped without a word.",
		"Every frame of a stream entry comes from the one sending endpoint the entry names, and all the frames of an entry arrive at one instant: the entry's clock does not move.",
		"The order on receive: a frame that is not a valid OLR2 frame is dropped; a reset is read next; a data frame then goes through the epoch rules of the plain mode (a frame from this session itself, a sender epoch of 0, or a receiver epoch other than 0 and than the session's own is dropped; a client that requires a targeted peer also drops receiver epoch 0 and any sender other than its confirmed peer); only a frame those rules accept is admitted by number. A frame they drop touches no stream and is never a gap: after a client's own reconnect, frames still on their way to its old epoch must not make a gap and a second reconnect.",
		"A receiver keeps one stream per sending endpoint: the sender epoch, the receiver epoch and the last sequence number accepted. A frame under another pair of epochs starts a new stream. A stream whose receiver epoch is not 0 must begin at 1; one whose receiver epoch is 0 (sent before the sender knew us) may begin at any number. Otherwise only last + 1 is accepted, and after 0xFFFFFFFF comes 1.",
		"A duplicate is a gap.",
		"Sequence 0 is delivered and touches no stream and takes no number. Empty data frames (the epoch announce) and keepalives always carry sequence 0, and so does a server's frame to an endpoint whose epoch it has not learned; a client's frames before it learns the server's epoch are numbered.",
		"A sender keeps one lane per destination (a client has one): the last number used under one pair of epochs. A lane restarts at 1 when either epoch of the pair (sender or receiver) differs from the last frame's. When the local epoch changes (a reconnect) every lane and every stream is dropped; a server drops a peer's lane with its queue. Resetting a client's peer binding without a new local epoch changes nothing.",
		"A server drops a peer's lane, with that peer's queue, once the queue has gone one minute untouched. The clock is the server's own sends to that peer (data, empty frames, smux pings; nothing the peer sends, and no broadcast, keepalive or window frame). The next frame to that peer is numbered 1 under the same pair of epochs, which a receiver that kept its stream reads as a gap, so a server must send each peer something at least once a minute (the Go server's smux pings every client every 10 seconds) or start a new sender epoch.",
		"A number is taken when the frame goes on the bridge, never when it is queued: a frame dropped as stale takes none, and a send that fails has spent its number.",
		"A gap on a client: nothing more is delivered from that stream and the session starts over (a reconnect). A gap on a server: that endpoint's stream is broken, its frames are dropped until the endpoint sends under a new sender epoch, and the server sends it a reset. The server keeps going.",
		"A reset has the server's epoch as sender, the sender epoch of the frame it answers as receiver, and as sequence the last number accepted from that endpoint, which is 0 when none was (a reset may carry sequence 0). The first reset goes out at the gap and does not count toward the rate: the first numbered frame that arrives on the broken stream after it is answered at once, and after that a reset is repeated at most once a second per sending endpoint (counted from the last repeat).",
		"A reset is acted on only by a client, only when its sender epoch is the confirmed peer's, its receiver epoch is the client's own, and, when an endpoint is latched for the peer, it comes from that endpoint. An endpoint is latched when the client admits a data frame (an empty one included) from its confirmed peer; before that a reset from any endpoint is taken. It starts the session over. A server ignores resets.",
		"The largest data frame is 16384 bytes, so the largest body is 16367 bytes; an encoder refuses a longer one. A receiver's table holds 256 streams, and when a new endpoint arrives the stream unseen longest is forgotten first.",
		"A receiver must not rely on a reset arriving: the bridge can lose it, and one that reaches a client before it knows the server's epoch is ignored. The repeats are what make a gap end in a reconnect.",
		"In senders, op send puts a body through the session's send path and frame is what must go on the bridge; peer_epoch is the receiver epoch the sender knows for that destination (0 when it does not know it yet); a server's to is the destination endpoint, and an empty to is a broadcast, which has no peer_epoch and always goes out with receiver epoch 0. Op keepalive gives the keepalive frame in the known peer epoch. Op new_local_epoch is a reconnect: the local epoch becomes epoch and every lane is dropped. Op lane_last stands for that many frames already sent on that lane.",
	}
}

func ktalkVectors() vectors {
	hello := []byte{0x68, 0x65, 0x6c, 0x6c, 0x6f}
	data := func(seq uint32) seqFrame {
		return seqFrame{senderEpoch: clientEpoch, receiverEpoch: serverEpoch, seq: seq, body: hello}
	}
	plain := append([]byte("OLR1"), 0x0C, 0x0C, 0x0C, 0x0C, 0x5E, 0x5E, 0x5E, 0x5E)
	plain = append(plain, hello...)
	validRaw, err := hex.DecodeString(mustFrame(data(1)))
	if err != nil {
		panic(err)
	}
	unknownKind := bytes.Clone(validRaw)
	unknownKind[12] = 2
	resetRaw, err := hex.DecodeString(resetHex(serverEpoch, clientEpoch, 7))
	if err != nil {
		panic(err)
	}
	resetWithBody := append(bytes.Clone(resetRaw), 0x00)
	invalid := func(name string, raw []byte, why string) invalidFrame {
		return invalidFrame{Name: name, Hex: hex.EncodeToString(raw), Error: why}
	}

	c, s, d := clientEpoch, serverEpoch, secondEpoch
	cli1, cli2, cli3 := ptr("cli00001"), ptr("cli00002"), ptr("cli00003")
	b := hexOf
	return vectors{
		Schema: 2,
		Layout: "magic OLR2 | sender_epoch u32be | receiver_epoch u32be | kind u8 (0 data, 1 reset) | seq u32be | body",
		Notes:  ktalkNotes(),
		Frames: []vectorFrame{
			validVector("data_first", data(1)),
			validVector("data_next", data(2)),
			validVector("data_last_before_wrap", data(0xFFFFFFFF)),
			validVector("keepalive_unknown_peer", seqFrame{senderEpoch: c}),
			validVector("keepalive_known_peer", seqFrame{senderEpoch: c, receiverEpoch: s}),
			validVector("reset", seqFrame{kind: seqKindReset, senderEpoch: s, receiverEpoch: c, seq: 7}),
			validVector("reset_seq_zero", seqFrame{kind: seqKindReset, senderEpoch: s, receiverEpoch: c}),
		},
		InvalidFrames: []invalidFrame{
			invalid("short_header", validRaw[:16], "fewer than 17 bytes"),
			invalid("plain_olr1", plain, "another magic"),
			invalid("unknown_kind_2", unknownKind, "a kind other than 0 or 1"),
			invalid("reset_with_body", resetWithBody, "a reset with a body"),
		},
		Streams: []vectorStream{
			{Name: "in_order", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames:    []string{dataTo(s, c, 1, 1), dataTo(s, c, 2, 2), dataTo(s, c, 3, 3)},
				Delivered: []string{b(1), b(2), b(3)}, Outcome: outcomeNone},
			{Name: "client_gap", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames:    []string{dataTo(s, c, 1, 1), dataTo(s, c, 2, 2), dataTo(s, c, 4, 4)},
				Delivered: []string{b(1), b(2)}, Outcome: "reconnect"},
			{Name: "client_frames_after_a_gap_are_dropped", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames:    []string{dataTo(s, c, 1, 1), dataTo(s, c, 2, 2), dataTo(s, c, 4, 4), dataTo(s, c, 5, 5)},
				Delivered: []string{b(1), b(2)}, Outcome: "reconnect"},
			{Name: "client_stale_frame_of_another_receiver_epoch_is_no_gap", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				// The middle frame is for the client's epoch before a reconnect: the epoch rules drop it, so
				// it touches no stream. Admitted first, its number would be a gap.
				Frames:    []string{dataTo(s, c, 1, 1), dataTo(s, d, 2, 9), dataTo(s, c, 2, 2)},
				Delivered: []string{b(1), b(2)}, Outcome: outcomeNone},
			{Name: "client_stale_frame_numbered_one_is_no_new_stream", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				// Admitted first, this frame would start a stream of its own at 1, and the next frame for
				// the client would then have to begin at 1 and be a gap.
				Frames:    []string{dataTo(s, c, 1, 1), dataTo(s, d, 1, 9), dataTo(s, c, 2, 2)},
				Delivered: []string{b(1), b(2)}, Outcome: outcomeNone},
			{Name: "duplicate", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames:    []string{dataTo(s, c, 1, 1), dataTo(s, c, 1, 1)},
				Delivered: []string{b(1)}, Outcome: "reconnect"},
			{Name: "first_to_my_epoch_not_one", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames: []string{dataTo(s, c, 2, 2)}, Delivered: []string{}, Outcome: "reconnect"},
			{Name: "reset_from_the_peer_starts_over", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames: []string{resetHex(s, c, 7)}, Delivered: []string{}, Outcome: "reconnect"},
			{Name: "reset_with_seq_zero_starts_over", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames: []string{resetHex(s, c, 0)}, Delivered: []string{}, Outcome: "reconnect"},
			{Name: "reset_from_another_epoch_is_ignored", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames: []string{resetHex(d, c, 7)}, Delivered: []string{}, Outcome: outcomeNone},
			{Name: "reset_for_another_receiver_is_ignored", Role: "client", Endpoint: "srv00001", LocalEpoch: c, PeerEpoch: s,
				Frames: []string{resetHex(s, d, 7)}, Delivered: []string{}, Outcome: outcomeNone},
			{Name: "reset_from_another_endpoint_is_ignored", Role: "client", Endpoint: "srv00002", LocalEpoch: c, PeerEpoch: s,
				LatchedEndpoint: "srv00001",
				Frames:          []string{resetHex(s, c, 7)}, Delivered: []string{}, Outcome: outcomeNone},
			{Name: "server_gap", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, s, 1, 1), dataTo(c, s, 3, 3)},
				Delivered: []string{b(1)}, Outcome: "reset_sent", Resets: []string{resetHex(s, c, 1)}},
			{Name: "server_frame_after_a_gap_is_answered_again", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, s, 1, 1), dataTo(c, s, 3, 3), dataTo(c, s, 4, 4), dataTo(c, s, 5, 5)},
				Delivered: []string{b(1)}, Outcome: "reset_sent",
				// The gap's reset, and one repeat: at most one a second.
				Resets: []string{resetHex(s, c, 1), resetHex(s, c, 1)}},
			{Name: "server_first_targeted_not_one", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, s, 2, 2)},
				Delivered: []string{}, Outcome: "reset_sent", Resets: []string{resetHex(s, c, 0)}},
			{Name: "untargeted_starts_anywhere", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, 0, 5, 5), dataTo(c, 0, 6, 6)},
				Delivered: []string{b(5), b(6)}, Outcome: outcomeNone},
			{Name: "untargeted_then_targeted", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, 0, 1, 1), dataTo(c, 0, 2, 2), dataTo(c, s, 1, 3)},
				Delivered: []string{b(1), b(2), b(3)}, Outcome: outcomeNone},
			{Name: "untargeted_gap_then_targeted", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, 0, 1, 1), dataTo(c, 0, 3, 3), dataTo(c, s, 1, 4)},
				Delivered: []string{b(1)}, Outcome: "reset_sent",
				Resets: []string{resetHex(s, c, 1), resetHex(s, c, 1)}},
			{Name: "wrap", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, 0, 0xFFFFFFFE, 0xFE), dataTo(c, 0, 0xFFFFFFFF, 0xFF), dataTo(c, 0, 1, 1)},
				Delivered: []string{b(0xFE), b(0xFF), b(1)}, Outcome: outcomeNone},
			{Name: "keepalive_between", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames: []string{
					dataTo(c, s, 1, 1),
					mustFrame(seqFrame{senderEpoch: c}),
					mustFrame(seqFrame{senderEpoch: c, receiverEpoch: s}),
					dataTo(c, s, 2, 2),
				},
				Delivered: []string{b(1), b(2)}, Outcome: outcomeNone},
			{Name: "new_sender_epoch_restarts", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, s, 1, 1), dataTo(c, s, 2, 2), dataTo(d, s, 1, 3)},
				Delivered: []string{b(1), b(2), b(3)}, Outcome: outcomeNone},
			{Name: "broken_stream_revived_by_a_new_sender_epoch", Role: "server", Endpoint: "cli00001", LocalEpoch: s,
				Frames:    []string{dataTo(c, s, 1, 1), dataTo(c, s, 3, 3), dataTo(d, s, 1, 4), dataTo(d, s, 2, 5)},
				Delivered: []string{b(1), b(4), b(5)}, Outcome: "reset_sent", Resets: []string{resetHex(s, c, 1)}},
		},
		Senders: []vectorSender{
			{Name: "client_numbers_before_and_after_it_learns_the_server", Role: "client", LocalEpoch: c, Steps: []senderStep{
				sendStep(nil, 0, "01", seqFrame{senderEpoch: c, seq: 1, body: []byte{1}}),
				sendStep(nil, 0, "02", seqFrame{senderEpoch: c, seq: 2, body: []byte{2}}),
				sendStep(nil, s, "03", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 1, body: []byte{3}}),
				sendStep(nil, s, "04", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 2, body: []byte{4}}),
			}},
			{Name: "client_empty_frames_and_keepalives_take_no_number", Role: "client", LocalEpoch: c, Steps: []senderStep{
				sendStep(nil, s, "", seqFrame{senderEpoch: c, receiverEpoch: s}),
				sendStep(nil, s, "05", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 1, body: []byte{5}}),
				keepaliveStep(0, seqFrame{senderEpoch: c}),
				keepaliveStep(s, seqFrame{senderEpoch: c, receiverEpoch: s}),
				sendStep(nil, s, "06", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 2, body: []byte{6}}),
			}},
			{Name: "numbers_wrap_from_ffffffff_to_one", Role: "client", LocalEpoch: c, Steps: []senderStep{
				{Op: "lane_last", PeerEpoch: ptr(s), Value: ptr(uint32(0xFFFFFFFE))},
				sendStep(nil, s, "01", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 0xFFFFFFFF, body: []byte{1}}),
				sendStep(nil, s, "02", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 1, body: []byte{2}}),
				sendStep(nil, s, "03", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 2, body: []byte{3}}),
			}},
			{Name: "numbering_restarts_with_a_new_local_epoch", Role: "client", LocalEpoch: c, Steps: []senderStep{
				sendStep(nil, s, "01", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 1, body: []byte{1}}),
				sendStep(nil, s, "02", seqFrame{senderEpoch: c, receiverEpoch: s, seq: 2, body: []byte{2}}),
				{Op: "new_local_epoch", Epoch: ptr(d)},
				sendStep(nil, s, "03", seqFrame{senderEpoch: d, receiverEpoch: s, seq: 1, body: []byte{3}}),
			}},
			{Name: "server_numbers_each_client_alone", Role: "server", LocalEpoch: s, Steps: []senderStep{
				sendStep(cli1, c, "01", seqFrame{senderEpoch: s, receiverEpoch: c, seq: 1, body: []byte{1}}),
				sendStep(cli2, d, "02", seqFrame{senderEpoch: s, receiverEpoch: d, seq: 1, body: []byte{2}}),
				sendStep(cli1, c, "03", seqFrame{senderEpoch: s, receiverEpoch: c, seq: 2, body: []byte{3}}),
				sendStep(cli2, d, "04", seqFrame{senderEpoch: s, receiverEpoch: d, seq: 2, body: []byte{4}}),
			}},
			{Name: "server_lane_restarts_when_the_clients_epoch_changes", Role: "server", LocalEpoch: s, Steps: []senderStep{
				sendStep(cli1, c, "01", seqFrame{senderEpoch: s, receiverEpoch: c, seq: 1, body: []byte{1}}),
				sendStep(cli1, c, "02", seqFrame{senderEpoch: s, receiverEpoch: c, seq: 2, body: []byte{2}}),
				sendStep(cli1, d, "03", seqFrame{senderEpoch: s, receiverEpoch: d, seq: 1, body: []byte{3}}),
			}},
			{Name: "server_unknown_epoch_and_broadcast_are_unsequenced", Role: "server", LocalEpoch: s, Steps: []senderStep{
				sendStep(cli3, 0, "01", seqFrame{senderEpoch: s, body: []byte{1}}),
				broadcastStep("02", seqFrame{senderEpoch: s, body: []byte{2}}),
				sendStep(cli3, c, "03", seqFrame{senderEpoch: s, receiverEpoch: c, seq: 1, body: []byte{3}}),
			}},
		},
	}
}

func readVectors(t *testing.T) vectors {
	t.Helper()
	raw, err := os.ReadFile(vectorFile)
	if err != nil {
		t.Fatal(err)
	}
	var v vectors
	if err := json.Unmarshal(raw, &v); err != nil {
		t.Fatal(err)
	}
	return v
}

func TestKtalkFrameVectors(t *testing.T) {
	v := readVectors(t)
	if v.Schema != 2 || len(v.Frames) == 0 || len(v.Streams) == 0 || len(v.Senders) == 0 || len(v.Notes) == 0 {
		t.Fatalf("the vectors file is empty or of another schema: schema %d, %d frames, %d streams, %d senders, %d notes",
			v.Schema, len(v.Frames), len(v.Streams), len(v.Senders), len(v.Notes))
	}
	for _, f := range v.Frames {
		t.Run("frame/"+f.Name, func(t *testing.T) { checkValidFrame(t, f) })
	}
	for _, f := range v.InvalidFrames {
		t.Run("invalid/"+f.Name, func(t *testing.T) {
			if _, ok := parseSeqFrame(mustDecodeHex(t, f.Hex)); ok {
				t.Fatalf("parseSeqFrame took %s (%s)", f.Hex, f.Error)
			}
		})
	}
	for _, st := range v.Streams {
		t.Run("stream/"+st.Name, func(t *testing.T) { replayStream(t, st) })
	}
	for _, sc := range v.Senders {
		t.Run("sender/"+sc.Name, func(t *testing.T) { replaySender(t, sc) })
	}
}

func checkValidFrame(t *testing.T, f vectorFrame) {
	t.Helper()
	got, ok := parseSeqFrame(mustDecodeHex(t, f.Hex))
	if !ok {
		t.Fatalf("parseSeqFrame refused %s", f.Hex)
	}
	if got.kind != f.Kind || got.senderEpoch != f.SenderEpoch || got.receiverEpoch != f.ReceiverEpoch ||
		got.seq != f.Seq || hex.EncodeToString(got.body) != f.BodyHex {
		t.Fatalf("parsed %+v, want %+v", got, f)
	}
	enc, err := encodeSeqFrame(seqFrame{
		kind: f.Kind, senderEpoch: f.SenderEpoch, receiverEpoch: f.ReceiverEpoch, seq: f.Seq,
		body: mustDecodeHex(t, f.BodyHex),
	})
	if err != nil || hex.EncodeToString(enc) != f.Hex {
		t.Fatalf("encoded %x (%v), want %s", enc, err, f.Hex)
	}
}

func replayStream(t *testing.T, st vectorStream) {
	t.Helper()
	js, c := newModeSession(t, frameSequenced, st.Role == "server", st.LocalEpoch)
	// All the frames of an entry arrive at one instant, on a clock the test
	// holds still: the repeat of a reset must not depend on the wall clock.
	instant := time.Unix(1_000_000, 0)
	js.seqNow = func() time.Time { return instant }
	if st.Role == "client" {
		js.peerEpoch.Store(st.PeerEpoch)
	}
	if st.LatchedEndpoint != "" {
		ep := st.LatchedEndpoint
		js.peerEndpoint.Store(&ep)
	}
	for _, h := range st.Frames {
		feed(t, js, st.Endpoint, mustDecodeHex(t, h))
	}
	if got := c.deliveredNow(); !equalStrings(got, st.Delivered) {
		t.Fatalf("delivered %v, want %v", got, st.Delivered)
	}
	reconnect := reconnectQueued(js)
	resets := make([]string, 0, len(st.Resets))
	for _, f := range resetsOf(c) {
		resets = append(resets, hex.EncodeToString(f))
	}
	if !equalStrings(resets, st.Resets) {
		t.Fatalf("resets sent %v, want %v", resets, st.Resets)
	}
	switch st.Outcome {
	case outcomeNone:
		if reconnect || len(resets) != 0 {
			t.Fatalf("outcome none, but reconnect=%v resets=%d", reconnect, len(resets))
		}
	case "reconnect":
		if !reconnect {
			t.Fatal("outcome reconnect, but none was requested")
		}
	case "reset_sent":
		if reconnect || len(resets) == 0 {
			t.Fatalf("outcome reset_sent, but reconnect=%v resets=%d", reconnect, len(resets))
		}
	default:
		t.Fatalf("unknown outcome %q", st.Outcome)
	}
}

// replaySender runs a scenario through the session's real send path: Send
// and SendTo queue, sendLoop numbers and puts on the bridge, and the frame
// the hook captured is compared.
func replaySender(t *testing.T, sc vectorSender) {
	t.Helper()
	js, c := newModeSession(t, frameSequenced, sc.Role == "server", sc.LocalEpoch)
	js.goLaunch(js.sendLoop)
	for i, step := range sc.Steps {
		switch step.Op {
		case "send":
			before := len(c.sentNow())
			if step.PeerEpoch != nil {
				setKnownPeerEpoch(js, step.To, *step.PeerEpoch)
			}
			body := mustDecodeHex(t, *step.BodyHex)
			var err error
			if step.To != nil && *step.To != "" {
				err = js.SendTo(*step.To, body)
			} else {
				err = js.Send(body)
			}
			if err != nil {
				t.Fatalf("step %d: %v", i, err)
			}
			waitUntil(t, 2*time.Second, "the frame never reached the bridge", func() bool { return len(c.sentNow()) > before })
			sent := c.sentNow()
			if got := hex.EncodeToString(sent[len(sent)-1]); got != step.Frame {
				t.Fatalf("step %d: the frame on the bridge is %s, want %s", i, got, step.Frame)
			}
		case "keepalive":
			setKnownPeerEpoch(js, nil, *step.PeerEpoch)
			frame, err := js.keepaliveFrame()
			if err != nil || hex.EncodeToString(frame) != step.Frame {
				t.Fatalf("step %d: keepalive %x (%v), want %s", i, frame, err, step.Frame)
			}
		case "new_local_epoch":
			js.startLocalEpoch(*step.Epoch)
		case "lane_last":
			js.seqMu.Lock()
			js.seqOut[js.relayKey("")] = &seqLane{sender: js.localEpoch.Load(), receiver: *step.PeerEpoch, last: *step.Value}
			js.seqMu.Unlock()
		default:
			t.Fatalf("step %d: unknown op %q", i, step.Op)
		}
	}
}

// setKnownPeerEpoch makes epoch the receiver epoch the session knows for the
// destination: a client's one peer, a server's endpoint to.
func setKnownPeerEpoch(js *Session, to *string, epoch uint32) {
	if js.onPeerData == nil {
		js.peerEpoch.Store(epoch)
		return
	}
	dest := ""
	if to != nil {
		dest = *to
	}
	js.peerEpochMu.Lock()
	js.peerEpochs[dest] = epoch
	js.peerEpochMu.Unlock()
}

func TestKtalkFrameVectorsFileIsCurrent(t *testing.T) {
	raw, err := json.MarshalIndent(ktalkVectors(), "", "  ")
	if err != nil {
		t.Fatal(err)
	}
	raw = append(raw, '\n')
	if *writeKtalkVectors {
		if werr := os.WriteFile(vectorFile, raw, 0o600); werr != nil {
			t.Fatal(werr)
		}
		return
	}
	have, err := os.ReadFile(vectorFile)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(have, raw) {
		t.Fatalf("%s is not what the table writes: rerun with -olcrtc.write-ktalk-vectors", vectorFile)
	}
}
