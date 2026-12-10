package jitsi

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

// ai-generated: the whole file (Kontur Talk engine, Task 6).

const (
	clientEpoch uint32 = 0x0C0C0C0C
	serverEpoch uint32 = 0x5E5E5E5E
	secondEpoch uint32 = 0x0D0D0D0D
)

// capture is what a session under test handed up and put on the bridge.
type capture struct {
	mu        sync.Mutex
	delivered []string
	froms     []string
	sentTo    []string
	sent      [][]byte
}

func (c *capture) onData(data []byte) {
	c.mu.Lock()
	c.delivered = append(c.delivered, hex.EncodeToString(data))
	c.mu.Unlock()
}

func (c *capture) onPeer(from string, data []byte) {
	c.mu.Lock()
	c.delivered = append(c.delivered, hex.EncodeToString(data))
	c.froms = append(c.froms, from)
	c.mu.Unlock()
}

// hook records what goes on the bridge, but not the relay window's marks.
func (c *capture) hook(to string, frame []byte) error {
	if isWindowFrame(frame) {
		return nil
	}
	c.mu.Lock()
	c.sentTo = append(c.sentTo, to)
	c.sent = append(c.sent, bytes.Clone(frame))
	c.mu.Unlock()
	return nil
}

func (c *capture) deliveredNow() []string {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([]string{}, c.delivered...)
}

func (c *capture) sentNow() [][]byte {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([][]byte{}, c.sent...)
}

// newModeSession is a session in the given frame mode, a server (peer mode)
// or a client (single peer), its bridge ready and its sends captured.
func newModeSession(t *testing.T, mode string, server bool, epoch uint32) (*Session, *capture) {
	t.Helper()
	c := &capture{}
	cfg := engine.Config{
		URL: testHost, Extra: map[string]string{credentialKeyRoom: testRoom, credentialKeyFrame: mode},
		OnData: c.onData, RequireTargetedPeer: !server,
	}
	if server {
		cfg.OnData = nil
		cfg.OnPeerData = c.onPeer
	}
	sess, err := New(context.Background(), cfg)
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	js, ok := sess.(*Session)
	if !ok {
		t.Fatalf("sess type = %T", sess)
	}
	t.Cleanup(func() { _ = js.Close() })
	js.localEpoch.Store(epoch)
	js.bridgeReady.Store(true)
	js.backlogGauge = func() int { return 0 }
	js.sendHook = c.hook
	return js, c
}

func feed(t *testing.T, js *Session, from string, frame []byte) {
	t.Helper()
	js.deliverBridgeMessage(makeBridgeMessageFrom(from, map[string]any{
		"msgPayload": map[string]any{"raw": encodeForTest(t, frame)},
	}), true)
}

func mustDecodeHex(t *testing.T, s string) []byte {
	t.Helper()
	b, err := hex.DecodeString(s)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

const (
	digits = "0123456789"
	lower  = "abcdefghij"
	upper  = "ABCDEFGHIJ"
)

// fakeClientName is a made-up endpoint id, the i-th.
func fakeClientName(i int) string { return fmt.Sprintf("cli%05d", i) }

func sequencedData(sender, receiver, seq uint32, body string) []byte {
	b, err := encodeSeqFrame(seqFrame{senderEpoch: sender, receiverEpoch: receiver, seq: seq, body: []byte(body)})
	if err != nil {
		panic(err)
	}
	return b
}

func equalStrings(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func TestASequencedSessionDropsAPlainFrame(t *testing.T) {
	js, c := newModeSession(t, frameSequenced, false, clientEpoch)
	js.peerEpoch.Store(serverEpoch)
	plain := []byte("OLR1")
	plain = binary.BigEndian.AppendUint32(plain, serverEpoch)
	plain = binary.BigEndian.AppendUint32(plain, clientEpoch)
	plain = append(plain, "hello"...)
	feed(t, js, "srv00001", plain)
	if got := c.deliveredNow(); len(got) != 0 {
		t.Fatalf("a sequenced session delivered %v of a plain frame", got)
	}
	if reconnectQueued(js) {
		t.Fatal("a plain frame made a sequenced session reconnect")
	}
}

func TestAClientGapRequestsAReconnectAndDeliversNothingAfter(t *testing.T) {
	logs := captureLogs(t)
	js, c := newModeSession(t, frameSequenced, false, clientEpoch)
	js.peerEpoch.Store(serverEpoch)
	for _, seq := range []uint32{1, 2, 4, 5} {
		feed(t, js, "srv00001", sequencedData(serverEpoch, clientEpoch, seq, digits[seq:seq+1]))
	}
	if got, want := c.deliveredNow(), []string{"31", "32"}; !equalStrings(got, want) {
		t.Fatalf("delivered %v, want %v", got, want)
	}
	if !reconnectQueued(js) {
		t.Fatal("no reconnect was requested")
	}
	// The queue holds one request however many are made, so count the
	// requests as they are logged, and the gap once.
	if n := strings.Count(logs.String(), "jitsi reconnect requested: sequence gap"); n != 1 {
		t.Fatalf("%d reconnects were requested, want 1", n)
	}
	if n := strings.Count(logs.String(), clientGapLine); n != 1 {
		t.Fatalf("the gap was logged %d times, want once", n)
	}
}

func TestAGapFromOnePeerResetsOnlyThatPeer(t *testing.T) {
	js, c := newModeSession(t, frameSequenced, true, serverEpoch)
	const first, second, third uint32 = 0x0C0C0C0C, 0x0C0C0C0D, 0x0C0C0C0E
	for _, seq := range []uint32{1, 3, 4} {
		feed(t, js, "cli00001", sequencedData(first, serverEpoch, seq, lower[seq:seq+1]))
	}
	for _, seq := range []uint32{1, 2, 3} {
		feed(t, js, "cli00002", sequencedData(second, serverEpoch, seq, upper[seq:seq+1]))
	}
	delivered := c.deliveredNow()
	want := []string{hex.EncodeToString([]byte("b")), hex.EncodeToString([]byte("B")),
		hex.EncodeToString([]byte("C")), hex.EncodeToString([]byte("D"))}
	if !equalStrings(delivered, want) {
		t.Fatalf("delivered %v, want %v", delivered, want)
	}
	sent := c.sentNow()
	if len(sent) != 2 {
		t.Fatalf("%d frames went out, want the gap's reset and one repeat for the frame after it", len(sent))
	}
	for i, frame := range sent {
		r, ok := parseSeqFrame(frame)
		if !ok || r.kind != seqKindReset || r.receiverEpoch != first || r.seq != 1 || r.senderEpoch != serverEpoch {
			t.Fatalf("reset %d is %x (%+v)", i, frame, r)
		}
		if got := c.sentTo[i]; got != "cli00001" {
			t.Fatalf("reset %d went to %q", i, got)
		}
	}
	if reconnectQueued(js) {
		t.Fatal("the server asked for a reconnect")
	}
	feed(t, js, "cli00001", sequencedData(third, serverEpoch, 1, "z"))
	if got := c.deliveredNow(); len(got) != 5 || got[4] != hex.EncodeToString([]byte("z")) {
		t.Fatalf("a restarted endpoint was not delivered again: %v", got)
	}
}

func TestAResetFromTheServerMakesTheClientStartOver(t *testing.T) {
	js, _ := newModeSession(t, frameSequenced, false, clientEpoch)
	js.peerEpoch.Store(serverEpoch)
	reset := func(sender, receiver uint32) []byte {
		b, err := encodeSeqFrame(seqFrame{kind: seqKindReset, senderEpoch: sender, receiverEpoch: receiver, seq: 3})
		if err != nil {
			t.Fatal(err)
		}
		return b
	}
	feed(t, js, "srv00001", reset(secondEpoch, clientEpoch)) // not the confirmed peer
	feed(t, js, "srv00001", reset(serverEpoch, secondEpoch)) // names another receiver
	if reconnectQueued(js) {
		t.Fatal("a reset that is not for this session started it over")
	}
	feed(t, js, "srv00001", reset(serverEpoch, clientEpoch))
	if !reconnectQueued(js) {
		t.Fatal("a reset from the confirmed peer did not start the session over")
	}
}

// A reset from another endpoint than the one latched for the peer does
// nothing, even with the right epochs: it is not the peer's word.
func TestAResetFromAnotherEndpointDoesNothing(t *testing.T) {
	js, _ := newModeSession(t, frameSequenced, false, clientEpoch)
	js.peerEpoch.Store(serverEpoch)
	feed(t, js, "srv00001", sequencedData(serverEpoch, clientEpoch, 1, "a")) // latches srv00001
	feed(t, js, "srv00002", resetFrame(serverEpoch, clientEpoch, 1))
	if reconnectQueued(js) {
		t.Fatal("a reset from an endpoint that is not the latched peer started the session over")
	}
	feed(t, js, "srv00001", resetFrame(serverEpoch, clientEpoch, 1))
	if !reconnectQueued(js) {
		t.Fatal("a reset from the latched peer did not start the session over")
	}
}

func TestAResetMeansNothingToAServer(t *testing.T) {
	js, _ := newModeSession(t, frameSequenced, true, serverEpoch)
	b, err := encodeSeqFrame(seqFrame{kind: seqKindReset, senderEpoch: clientEpoch, receiverEpoch: serverEpoch, seq: 1})
	if err != nil {
		t.Fatal(err)
	}
	feed(t, js, "cli00001", b)
	if reconnectQueued(js) {
		t.Fatal("a server reconnected for a reset")
	}
}

func TestTheSenderStampsAtSendTimeNotAtQueueTime(t *testing.T) {
	js, c := newModeSession(t, frameSequenced, false, clientEpoch)
	js.peerEpoch.Store(serverEpoch)
	first, err := js.encodeBridgeFrame([]byte("one"), "")
	if err != nil {
		t.Fatal(err)
	}
	second, _ := js.encodeBridgeFrame([]byte("two"), "")
	js.localEpoch.Store(secondEpoch)
	third, _ := js.encodeBridgeFrame([]byte("three"), "")
	for _, f := range [][]byte{first, second, third} {
		js.sendBridgeFrame("", f)
	}
	sent := c.sentNow()
	if len(sent) != 1 {
		t.Fatalf("%d frames reached the bridge, want the one that is not stale", len(sent))
	}
	if f, ok := parseSeqFrame(sent[0]); !ok || f.seq != 1 || f.senderEpoch != secondEpoch || string(f.body) != "three" {
		t.Fatalf("the frame on the bridge is %+v", f)
	}

	js.seqMu.Lock()
	js.seqOut[""].last = 0xFFFFFFFF
	js.seqMu.Unlock()
	next, _ := js.encodeBridgeFrame([]byte("four"), "")
	js.sendBridgeFrame("", next)
	sent = c.sentNow()
	if f, _ := parseSeqFrame(sent[len(sent)-1]); f.seq != 1 {
		t.Fatalf("after 0xFFFFFFFF the next number is %d, want 1", f.seq)
	}
}

func TestAPeerModeFrameToAnUnknownEpochGoesUnsequenced(t *testing.T) {
	js, c := newModeSession(t, frameSequenced, true, serverEpoch)
	frame, err := js.encodeBridgeFrame([]byte("hi"), "cli00009")
	if err != nil {
		t.Fatal(err)
	}
	js.sendBridgeFrame("cli00009", frame)
	js.peerEpochMu.Lock()
	js.peerEpochs["cli00009"] = clientEpoch
	js.peerEpochMu.Unlock()
	frame, _ = js.encodeBridgeFrame([]byte("hi"), "cli00009")
	js.sendBridgeFrame("cli00009", frame)
	sent := c.sentNow()
	if len(sent) != 2 {
		t.Fatalf("%d frames went out, want 2", len(sent))
	}
	if f, _ := parseSeqFrame(sent[0]); f.seq != 0 || f.receiverEpoch != 0 {
		t.Fatalf("a frame to an unknown epoch went out as %+v", f)
	}
	if f, _ := parseSeqFrame(sent[1]); f.seq != 1 || f.receiverEpoch != clientEpoch {
		t.Fatalf("a frame to a known epoch went out as %+v", f)
	}
}

func TestAnEmptyFrameGoesOutUnsequenced(t *testing.T) {
	js, c := newModeSession(t, frameSequenced, false, clientEpoch)
	js.peerEpoch.Store(serverEpoch)
	empty, _ := js.encodeBridgeFrame(nil, "")
	js.sendBridgeFrame("", empty)
	data, _ := js.encodeBridgeFrame([]byte("x"), "")
	js.sendBridgeFrame("", data)
	sent := c.sentNow()
	if f, _ := parseSeqFrame(sent[0]); f.seq != 0 || len(f.body) != 0 {
		t.Fatalf("the epoch announce went out as %+v", f)
	}
	if f, _ := parseSeqFrame(sent[1]); f.seq != 1 {
		t.Fatalf("the first data frame is numbered %d, want 1", f.seq)
	}
}

func TestStreamTablesAreBounded(t *testing.T) {
	js, c := newModeSession(t, frameSequenced, true, serverEpoch)
	for i := range maxPeerEpochs + 1 {
		from := fakeClientName(i)
		feed(t, js, from, sequencedData(clientEpoch+uint32(i), serverEpoch, 1, "x"))
	}
	js.seqMu.Lock()
	n := len(js.seqIn)
	js.seqMu.Unlock()
	if n != maxPeerEpochs {
		t.Fatalf("the stream table holds %d, want %d", n, maxPeerEpochs)
	}
	if got := len(c.deliveredNow()); got != maxPeerEpochs+1 {
		t.Fatalf("%d frames were delivered, want %d", got, maxPeerEpochs+1)
	}
}

func TestTheStreamUnseenLongestIsForgottenFirst(t *testing.T) {
	js, _ := newModeSession(t, frameSequenced, true, serverEpoch)
	name := fakeClientName
	for i := range maxPeerEpochs {
		feed(t, js, name(i), sequencedData(clientEpoch+uint32(i), serverEpoch, 1, "x"))
	}
	feed(t, js, name(0), sequencedData(clientEpoch, serverEpoch, 2, "x")) // 0 is seen again
	feed(t, js, name(maxPeerEpochs), sequencedData(clientEpoch+maxPeerEpochs, serverEpoch, 1, "x"))
	js.seqMu.Lock()
	defer js.seqMu.Unlock()
	if _, kept := js.seqIn[name(0)]; !kept {
		t.Fatal("the stream seen last was forgotten")
	}
	if _, kept := js.seqIn[name(1)]; kept {
		t.Fatal("the stream unseen longest was kept")
	}
}

// ResetPeer changes no epoch and so keeps the tables, see TestResetPeerLeavesTheNumberingAlone.
func TestEveryEpochChangeDropsLanesAndStreams(t *testing.T) {
	js, _ := newModeSession(t, frameSequenced, true, serverEpoch)
	feed(t, js, "cli00001", sequencedData(clientEpoch, serverEpoch, 1, "x"))
	js.seqMu.Lock()
	js.seqOut["cli00001"] = &seqLane{last: 9}
	js.seqMu.Unlock()
	js.startLocalEpoch(secondEpoch)
	if got := js.localEpoch.Load(); got != secondEpoch {
		t.Fatalf("the local epoch is 0x%08x", got)
	}
	js.seqMu.Lock()
	defer js.seqMu.Unlock()
	if len(js.seqIn) != 0 || len(js.seqOut) != 0 {
		t.Fatalf("%d streams and %d lanes survived", len(js.seqIn), len(js.seqOut))
	}
}

func TestALostFrameOnTheRelayIsAResetNotDamage(t *testing.T) {
	m := newRelayModel(t)
	var got seqLog
	var dataFrames atomic.Int64
	m.dropData = func(from string, frame []byte) bool {
		if from != "endpoint-a" || len(frame) <= seqHeaderLen {
			return false
		}
		return dataFrames.Add(1) == 40
	}
	a, b := joinPair(t, m, &got, frameSequenced)
	sendFrames(t, a.Send, 1, 60)
	waitUntil(t, 5*time.Second, "the receiver never saw the hole", func() bool { return reconnectQueued(b) })
	// The first frame was data frame 1, so 39 went through before the lost one.
	if at, ok := got.inOrder(0, 39); !ok {
		t.Fatalf("the receiver's frames depart from the order sent at %d (it holds %d)", at, got.count())
	}
	time.Sleep(100 * time.Millisecond)
	if n := got.count(); n != 39 {
		t.Fatalf("%d frames reached onData, want the 39 before the hole", n)
	}
}

func TestSixPullsThroughAStallingRelayArriveWholeSequenced(t *testing.T) {
	sixPulls(t, frameSequenced)
}

func TestSequencedFrameSizeLimit(t *testing.T) {
	if _, err := encodeSeqFrame(seqFrame{body: make([]byte, bridgeMaxMessageSize-seqHeaderLen)}); err != nil {
		t.Fatalf("a body of %d bytes: %v", bridgeMaxMessageSize-seqHeaderLen, err)
	}
	if _, err := encodeSeqFrame(seqFrame{body: make([]byte, bridgeMaxMessageSize-seqHeaderLen+1)}); !errors.Is(err, ErrSendTooLarge) {
		t.Fatalf("one byte more: %v, want ErrSendTooLarge", err)
	}
	js, _ := newModeSession(t, frameSequenced, false, clientEpoch)
	if _, err := js.encodeBridgeFrame(make([]byte, bridgeMaxMessageSize-seqHeaderLen+1), ""); !errors.Is(err, ErrSendTooLarge) {
		t.Fatalf("a session's frame one byte too large: %v", err)
	}
}

func TestNewRefusesAnUnknownFrameMode(t *testing.T) {
	_, err := New(context.Background(), engine.Config{
		URL: testHost, Extra: map[string]string{credentialKeyRoom: testRoom, credentialKeyFrame: "seq9"},
		OnData: func([]byte) {},
	})
	if !errors.Is(err, ErrUnknownFrameMode) {
		t.Fatalf("New with frame mode seq9: %v, want ErrUnknownFrameMode", err)
	}
}

func TestARefreshDoesNotChangeTheFrameMode(t *testing.T) {
	for _, mode := range []string{"", frameSequenced} {
		js, _ := newModeSession(t, mode, false, clientEpoch)
		other := map[string]string{"": frameSequenced, frameSequenced: ""}[mode]
		js.refresh = func(context.Context) (engine.Credentials, error) {
			return engine.Credentials{URL: testHost, Extra: map[string]string{
				credentialKeyRoom: testRoom, credentialKeyFrame: other,
			}}, nil
		}
		if err := js.refreshCredentials(context.Background()); err != nil {
			t.Fatal(err)
		}
		if js.sequenced != (mode == frameSequenced) {
			t.Fatalf("a refresh changed the frame mode of a session started in %q", mode)
		}
	}
}

// ---- fix round 1 ----

// A client's ResetPeer (a liveness death above the engine) changes no epoch:
// the server's next numbered frame of the same epoch must still be taken.
func TestResetPeerLeavesTheNumberingAlone(t *testing.T) {
	logs := captureLogs(t)
	js, c := newModeSession(t, frameSequenced, false, clientEpoch)
	js.peerEpoch.Store(serverEpoch)
	feed(t, js, "srv00001", sequencedData(serverEpoch, clientEpoch, 1, "a"))
	feed(t, js, "srv00001", sequencedData(serverEpoch, clientEpoch, 2, "b"))
	js.ResetPeer()
	feed(t, js, "srv00001", sequencedData(serverEpoch, clientEpoch, 3, "c"))
	if got, want := len(c.deliveredNow()), 3; got != want {
		t.Fatalf("%d frames delivered, want %d: the frame after ResetPeer was read as a gap", got, want)
	}
	if reconnectQueued(js) {
		t.Fatal("ResetPeer made the next numbered frame a gap and queued a reconnect")
	}
	if strings.Contains(logs.String(), FrameGapLog) {
		t.Fatal("ResetPeer made a false " + FrameGapLog + " line")
	}
}

func resetFrame(sender, receiver, seq uint32) []byte {
	b, err := encodeSeqFrame(seqFrame{kind: seqKindReset, senderEpoch: sender, receiverEpoch: receiver, seq: seq})
	if err != nil {
		panic(err)
	}
	return b
}

// resetsOf is the reset frames a capture holds.
func resetsOf(c *capture) [][]byte {
	var out [][]byte
	for _, f := range c.sentNow() {
		if p, ok := parseSeqFrame(f); ok && p.kind == seqKindReset {
			out = append(out, f)
		}
	}
	return out
}

// The bridge may drop the reset as it dropped the frame. The client's next
// frame is on a broken stream and is answered with the reset again.
func TestALostResetIsSentAgainAndTheClientStillReconnects(t *testing.T) {
	m := newRelayModel(t)
	srv := m.join("endpoint-srv", serverEpoch, nil, func(string, []byte) {}, frameSequenced)
	cli := m.join("endpoint-cli", clientEpoch, func([]byte) {}, nil, frameSequenced)
	cli.peerEpoch.Store(serverEpoch)
	var clientData, resetsLost atomic.Int64
	m.dropData = func(from string, frame []byte) bool {
		f, ok := parseSeqFrame(frame)
		if !ok {
			return false
		}
		switch {
		case from == "endpoint-cli" && f.kind == seqKindData && len(f.body) > 0:
			return clientData.Add(1) == 3 // the bridge loses the third frame
		case from == "endpoint-srv" && f.kind == seqKindReset:
			return resetsLost.Add(1) == 1 // and the first reset
		}
		return false
	}
	if err := cli.Send([]byte("hello")); err != nil {
		t.Fatal(err)
	}
	waitUntil(t, 2*time.Second, "the server never learned the client", func() bool {
		return srv.echoerEpoch("endpoint-cli") != 0
	})
	sendFrames(t, cli.Send, 1, 12)
	waitUntil(t, 5*time.Second, "the client never reconnected after its first reset was lost", func() bool {
		return reconnectQueued(cli)
	})
	if got := resetsLost.Load(); got < 2 {
		t.Fatalf("%d resets were put on the bridge, want the lost one and a repeat", got)
	}
}

// A gap in a client's run before it knew the server's epoch is answered with
// a reset it must ignore; its next frames, under the pair it then knows, are
// answered again, and that one it takes.
func TestAGapBeforeTheClientKnewTheServerEndsInItsReconnect(t *testing.T) {
	srv, out := newModeSession(t, frameSequenced, true, serverEpoch)
	untargeted := func(seq uint32) []byte { return sequencedData(clientEpoch, 0, seq, "u") }
	feed(t, srv, "cli00001", untargeted(1))
	feed(t, srv, "cli00001", untargeted(3))
	feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, 1, "t"))
	resets := resetsOf(out)
	if len(resets) != 2 {
		t.Fatalf("%d resets, want the gap's and the answer to the next frame", len(resets))
	}
	cli, _ := newModeSession(t, frameSequenced, false, clientEpoch)
	feed(t, cli, "srv00001", resets[0]) // the client does not know the server yet
	if reconnectQueued(cli) {
		t.Fatal("a client that does not know the server acted on a reset")
	}
	cli.peerEpoch.Store(serverEpoch)
	feed(t, cli, "srv00001", resets[1])
	if !reconnectQueued(cli) {
		t.Fatal("the client never took the reset sent after it knew the server")
	}
}

// Frames on a broken stream are answered with a reset, but not each one:
// ten of them at once make one more reset.
func TestTenFramesOnABrokenStreamMakeOneMoreReset(t *testing.T) {
	srv, out := newModeSession(t, frameSequenced, true, serverEpoch)
	instant := time.Unix(1_000_000, 0) // ten frames at one instant, whatever the machine does
	srv.seqNow = func() time.Time { return instant }
	feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, 1, "a"))
	feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, 3, "c"))
	if got := len(resetsOf(out)); got != 1 {
		t.Fatalf("%d resets at the gap, want 1", got)
	}
	for seq := uint32(4); seq < 14; seq++ {
		feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, seq, "x"))
	}
	if got := len(resetsOf(out)); got != 2 {
		t.Fatalf("%d resets in all, want the gap's and one more", got)
	}
	if got := len(out.deliveredNow()); got != 1 {
		t.Fatalf("%d frames delivered, want only the first", got)
	}
}

// The repeat is at most once a second for one sending endpoint, and another
// endpoint's broken stream has its own clock.
func TestTheResetIsRepeatedAtMostOnceASecondPerEndpoint(t *testing.T) {
	srv, out := newModeSession(t, frameSequenced, true, serverEpoch)
	now := time.Unix(1_000_000, 0)
	srv.seqNow = func() time.Time { return now }
	const other uint32 = 0x0C0C0C0F
	feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, 1, "a"))
	feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, 3, "c")) // gap: reset 1
	feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, 4, "d")) // reset 2
	now = now.Add(999 * time.Millisecond)
	feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, 5, "e")) // too soon
	if got := len(resetsOf(out)); got != 2 {
		t.Fatalf("%d resets inside the second, want 2", got)
	}
	now = now.Add(time.Millisecond)
	feed(t, srv, "cli00001", sequencedData(clientEpoch, serverEpoch, 6, "f")) // a second since reset 2
	if got := len(resetsOf(out)); got != 3 {
		t.Fatalf("%d resets after the second, want 3", got)
	}
	feed(t, srv, "cli00002", sequencedData(other, serverEpoch, 2, "x")) // another endpoint: its own gap
	feed(t, srv, "cli00002", sequencedData(other, serverEpoch, 3, "y"))
	resets := resetsOf(out)
	if len(resets) != 5 {
		t.Fatalf("%d resets after a second endpoint broke, want 5", len(resets))
	}
	if f, _ := parseSeqFrame(resets[4]); f.receiverEpoch != other || f.seq != 0 || f.senderEpoch != serverEpoch {
		t.Fatalf("the repeated reset for the second endpoint is %+v", f)
	}
}

// One server, two clients, one of them stalled, in the sequenced mode: every
// destination has its own numbering, so nothing reads as a gap, and no reset
// crosses the relay.
func TestAStalledPeerDoesNotHoldAnotherSequenced(t *testing.T) {
	logs := captureLogs(t)
	resets := stalledPeerDoesNotHoldAnother(t, frameSequenced)
	if n := resets.Load(); n != 0 {
		t.Fatalf("%d reset frames crossed the relay, want none", n)
	}
	if strings.Contains(logs.String(), FrameGapLog) {
		t.Fatal("a " + FrameGapLog + " line was logged")
	}
}

// The keepalive bridgeKeepalive puts on the bridge is an empty data frame
// with no number, in the receiver epoch the session knows: 0 before a peer is
// confirmed, the peer's after.
func TestTheKeepaliveFrameIsUnsequencedAndCarriesTheKnownPeerEpoch(t *testing.T) {
	js, _ := newModeSession(t, frameSequenced, false, clientEpoch)
	for _, peer := range []uint32{0, serverEpoch} {
		js.peerEpoch.Store(peer)
		frame, err := js.keepaliveFrame()
		if err != nil {
			t.Fatal(err)
		}
		want, _ := encodeSeqFrame(seqFrame{senderEpoch: clientEpoch, receiverEpoch: peer})
		if !bytes.Equal(frame, want) {
			t.Fatalf("peer epoch 0x%08x: keepalive %x, want %x", peer, frame, want)
		}
	}
	// A frame the sender numbers after the keepalives starts the lane at 1.
	data, _ := js.encodeBridgeFrame([]byte("x"), "")
	js.sendBridgeFrame("", data)
	f, _ := parseSeqFrame(data)
	if f.seq != 1 {
		t.Fatalf("the first data frame after the keepalives is numbered %d, want 1", f.seq)
	}
}

// F5: the "Wire rules" statement about an idle peer's lane. The clock is the
// server's last send to that peer through SendTo; once the queue has been
// untouched for peerQueueIdle a drain pass drops the lane with the queue, and
// the next frame is numbered 1 under the same pair of epochs, which a
// receiver that kept its stream reads as a gap.
func TestAnIdlePeersLaneRestartsAtOneUnderTheSameEpochs(t *testing.T) {
	const peer = "cli00001"
	js, c := newModeSession(t, frameSequenced, true, serverEpoch)
	js.peerEpochMu.Lock()
	js.peerEpochs[peer] = clientEpoch
	js.peerEpochMu.Unlock()
	send := func() {
		t.Helper()
		if err := js.SendTo(peer, []byte("x")); err != nil {
			t.Fatal(err)
		}
		js.drainPeerQueues()
	}
	send()
	send()
	if sent := c.sentNow(); len(sent) != 2 {
		t.Fatalf("%d frames went out, want 2", len(sent))
	}
	js.peerQueueMu.Lock()
	js.peerQueues[peer].lastUsed = time.Now().Add(-2 * peerQueueIdle)
	js.peerQueueMu.Unlock()
	js.drainPeerQueues() // a pass with nothing to send reaps
	js.seqMu.Lock()
	lanes := len(js.seqOut)
	js.seqMu.Unlock()
	if lanes != 0 {
		t.Fatalf("%d lanes survived an idle peer's reap", lanes)
	}
	send()
	sent := c.sentNow()
	if len(sent) != 3 {
		t.Fatalf("%d frames went out, want 3", len(sent))
	}
	last, _ := parseSeqFrame(sent[2])
	before, _ := parseSeqFrame(sent[1])
	if before.seq != 2 {
		t.Fatalf("the frame before the idle time is numbered %d, want 2", before.seq)
	}
	if last.seq != 1 || last.senderEpoch != before.senderEpoch || last.receiverEpoch != before.receiverEpoch {
		t.Fatalf("the frame after it is %+v, want seq 1 under the epochs of %+v", last, before)
	}
}
