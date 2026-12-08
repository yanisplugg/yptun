package jitsi

import (
	"encoding/binary"
	"encoding/hex"
	"sync"
	"testing"
)

// ai-generated: the whole file (Kontur Talk engine, Task 6). Guards: both
// tests hold before and after the sequence-number change, which is their
// point: a plain jitsi session's wire stays what clients in the field speak.

func TestPlainJitsiFramesAreByteForByteAsBefore(t *testing.T) {
	js := newSilentSession(t)
	js.localEpoch.Store(0x10203040)
	js.peerEpoch.Store(0)

	hello, err := js.encodeBridgeFrame([]byte("hello"), "")
	if err != nil {
		t.Fatal(err)
	}
	if got, want := hex.EncodeToString(hello), "4f4c52311020304000000000"+"68656c6c6f"; got != want {
		t.Fatalf("data frame = %s, want %s", got, want)
	}
	keepalive, err := js.encodeBridgeFrame(nil, "")
	if err != nil {
		t.Fatal(err)
	}
	if got, want := hex.EncodeToString(keepalive), "4f4c52311020304000000000"; got != want {
		t.Fatalf("keepalive frame = %s, want %s", got, want)
	}

	// The keepalive bridgeKeepalive sends is the same bytes.
	ka, err := js.keepaliveFrame()
	if err != nil {
		t.Fatal(err)
	}
	if got, want := hex.EncodeToString(ka), "4f4c52311020304000000000"; got != want {
		t.Fatalf("keepaliveFrame() = %s, want %s", got, want)
	}

	var mu sync.Mutex
	var sent [][]byte
	js.bridgeReady.Store(true)
	js.backlogGauge = func() int { return 0 }
	js.sendHook = func(_ string, frame []byte) error {
		mu.Lock()
		sent = append(sent, append([]byte(nil), frame...))
		mu.Unlock()
		return nil
	}
	js.sendBridgeFrame("", hello)
	mu.Lock()
	defer mu.Unlock()
	if len(sent) != 1 || hex.EncodeToString(sent[0]) != "4f4c52311020304000000000"+"68656c6c6f" {
		t.Fatalf("sendBridgeFrame handed the hook %x, want the frame unchanged", sent)
	}
}

func TestAPlainSessionDropsASequencedFrame(t *testing.T) {
	js := newSilentSession(t)
	var delivered int
	js.onData = func([]byte) { delivered++ }
	js.localEpoch.Store(0x10203040)
	js.peerEpoch.Store(0x0C0C0C0C)

	// OLR2, sender epoch, receiver epoch, kind 0, seq 1, "hello": by hand.
	frame := []byte("OLR2")
	frame = binary.BigEndian.AppendUint32(frame, 0x0C0C0C0C)
	frame = binary.BigEndian.AppendUint32(frame, 0x10203040)
	frame = append(frame, 0)
	frame = binary.BigEndian.AppendUint32(frame, 1)
	frame = append(frame, "hello"...)

	js.deliverBridgeMessage(makeBridgeMessageFrom("cli00001", map[string]any{
		"msgPayload": map[string]any{"raw": encodeForTest(t, frame)},
	}), true)
	if delivered != 0 {
		t.Fatalf("a plain session delivered %d sequenced frames", delivered)
	}
	if reconnectQueued(js) {
		t.Fatal("a sequenced frame made a plain session reconnect")
	}
}
