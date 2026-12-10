package testhooks

import (
	"context"
	"testing"
	"time"
)

// ai-generated: whole file, cover for what the hooks do in every build.

// atOnce bounds how long a hook with nothing to do may take.
const atOnce = 50 * time.Millisecond

// Whatever the build, BeforeBridgeOpen must return at once when no delay is
// configured.
func TestBeforeBridgeOpenIsFreeWithoutDelay(t *testing.T) {
	t.Setenv("OLCRTC_TEST_BRIDGE_DELAY", "")
	start := time.Now()
	BeforeBridgeOpen()
	if d := time.Since(start); d > atOnce {
		t.Fatalf("BeforeBridgeOpen took %v with no delay configured", d)
	}
}

func TestEnabledMatchesTheBuild(t *testing.T) {
	if Enabled != tagged {
		t.Fatalf("Enabled = %v, want %v for this build", Enabled, tagged)
	}
}

// Whatever the build, DropProviderAfter must return at once, dropping
// nothing, when no drop is configured. ai-generated (olcrtc#19).
func TestDropProviderAfterIsFreeWithoutDelay(t *testing.T) {
	t.Setenv("OLCRTC_TEST_PROVIDER_DROP_AFTER", "")
	start := time.Now()
	DropProviderAfter(context.Background(), func() { t.Error("dropped with no drop configured") })
	if d := time.Since(start); d > atOnce {
		t.Fatalf("DropProviderAfter took %v with no drop configured", d)
	}
}

// The fixed Jitsi relay window is a hook of the tagged build alone: whatever
// the environment says, a release build sizes its windows per leg.
func TestRelayWindowFixedFollowsTheBuild(t *testing.T) {
	t.Setenv("OLCRTC_TEST_JITSI_RELAY_WINDOW", "524288")
	want := uint64(0)
	if tagged {
		want = 524288
	}
	if got := RelayWindowFixed(); got != want {
		t.Fatalf("RelayWindowFixed() = %d, want %d for this build", got, want)
	}
	t.Setenv("OLCRTC_TEST_JITSI_RELAY_WINDOW", "abc")
	if got := RelayWindowFixed(); got != 0 {
		t.Fatalf("RelayWindowFixed() = %d for an unparsable value, want 0", got)
	}
}

// The relay-only TURN-over-443 hook is a tagged build's alone.
func TestICERelayTURNS443FollowsTheBuild(t *testing.T) {
	t.Setenv("OLCRTC_TEST_ICE_RELAY", "turns443")
	if got := ICERelayTURNS443(); got != tagged {
		t.Fatalf("ICERelayTURNS443() = %v, want %v for this build", got, tagged)
	}
	t.Setenv("OLCRTC_TEST_ICE_RELAY", "")
	if ICERelayTURNS443() {
		t.Fatal("ICERelayTURNS443() true for an empty value")
	}
	t.Setenv("OLCRTC_TEST_ICE_RELAY", "x")
	if ICERelayTURNS443() {
		t.Fatal("ICERelayTURNS443() true for an unknown value")
	}
}
