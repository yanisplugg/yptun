package jitsi

import (
	"slices"
	"testing"

	"github.com/pion/webrtc/v4"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

// ai-generated: whole file (Kontur Talk engine, Task 7).

// turnServers is what a Jitsi deployment names: a STUN server and two TURN
// hosts, the first on udp and tls, the second on tls only.
func turnServers() []webrtc.ICEServer {
	return []webrtc.ICEServer{
		{URLs: []string{"stun:s1:3478"}},
		{
			URLs:     []string{"turn:h1:443?transport=udp", "turns:h1:443?transport=tcp"},
			Username: "u", Credential: "c",
		},
		{URLs: []string{"turns:h2:443?transport=tcp"}, Username: "u", Credential: "c"},
	}
}

func urlsOf(in []webrtc.ICEServer) []string {
	var out []string
	for _, srv := range in {
		out = append(out, srv.URLs...)
	}
	return out
}

// A plain session hands every TURN host to the media stack, as it always did.
// Guard: passes before and after Task 7 (the session-level twin,
// TestAPlainSessionOffersEveryTURNHost, needs the new iceConfig).
func TestAPlainSessionPathKeepsEveryTURNHost(t *testing.T) {
	got := urlsOf(engine.NormaliseICEServers(turnServers()))
	want := []string{"stun:s1:3478", "turn:h1:443?transport=udp", "turns:h1:443?transport=tcp", "turns:h2:443?transport=tcp"}
	if !slices.Equal(got, want) {
		t.Fatalf("urls %v, want %v", got, want)
	}
}
