package vp8channel

import (
	"context"
	"sync"
	"testing"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
	enginebuiltin "github.com/openlibrecommunity/olcrtc/internal/engine/builtin"
	"github.com/openlibrecommunity/olcrtc/internal/transport"
)

func TestVP8ChannelTellsTheEngineItsSide(t *testing.T) {
	var (
		mu   sync.Mutex
		seen []enginebuiltin.Config
	)
	name := "vp8channel-role-recorder"
	enginebuiltin.Register(name, func(_ context.Context, cfg enginebuiltin.Config) (engine.Session, error) {
		mu.Lock()
		seen = append(seen, cfg)
		mu.Unlock()
		return &fakeEngineSession{stream: &fakeVideoStream{canSend: true}}, nil
	})

	open := func(onPeer func(string, []byte)) {
		t.Helper()
		tr, err := New(context.Background(), transport.Config{
			Provider:   name,
			DeviceID:   "role",
			OnPeerData: onPeer,
			Options:    Options{FPS: 30, BatchSize: 1},
		})
		if err != nil {
			t.Fatalf("New() error = %v", err)
		}
		_ = tr.Close()
	}
	open(func(string, []byte) {})
	open(nil)

	mu.Lock()
	defer mu.Unlock()
	if len(seen) != 2 {
		t.Fatalf("engine opened %d times, want 2", len(seen))
	}
	for i, want := range []bool{true, false} {
		if seen[i].ServerSide != want {
			t.Errorf("open %d: ServerSide = %v, want %v", i, seen[i].ServerSide, want)
		}
		if seen[i].OnPeerData != nil {
			t.Errorf("open %d: OnPeerData reached the engine", i)
		}
	}
}
