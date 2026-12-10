//go:build olcrtc_testhooks

// Package testhooks holds knobs a test build may turn that a release build
// does not even contain. With the olcrtc_testhooks tag the functions here read
// the environment; without it they are empty and the compiler drops them.
package testhooks

import (
	"context"
	"os"
	"strconv"
	"time"

	"github.com/openlibrecommunity/olcrtc/internal/logger"
)

// ai-generated: the whole file.

// Enabled reports whether this binary was built with the hooks.
const Enabled = true

// bridgeDelayEnv names the variable BeforeBridgeOpen reads.
const bridgeDelayEnv = "OLCRTC_TEST_BRIDGE_DELAY"

// providerDropEnv names the variable DropProviderAfter reads. ai-generated
// (olcrtc#19).
const providerDropEnv = "OLCRTC_TEST_PROVIDER_DROP_AFTER"

// privateTargetsEnv names the variable AllowPrivateTargets reads.
// ai-generated (egress hardening).
const privateTargetsEnv = "OLCRTC_TEST_ALLOW_PRIVATE_TARGETS"

// BeforeBridgeOpen sleeps for OLCRTC_TEST_BRIDGE_DELAY (a Go duration) before
// a Jitsi session opens its bridge. The gate's S6 uses it to make a server
// come up after the client, the ordering that lost the hello in olcbox#22.
// An unset, zero or negative value delays nothing. So does one that is not a
// duration, but that one is logged: a mistyped delay must not pass unnoticed
// for a run that tested a late bridge.
func BeforeBridgeOpen() {
	v := os.Getenv(bridgeDelayEnv)
	if v == "" {
		return
	}
	d, err := time.ParseDuration(v)
	if err != nil {
		logger.Warnf("testhooks: %s=%q ignored: %v", bridgeDelayEnv, v, err)
		return
	}
	if d <= 0 {
		return
	}
	logger.Infof("testhooks: bridge opens %s late", d)
	time.Sleep(d)
}

// DropProviderAfter calls drop once, OLCRTC_TEST_PROVIDER_DROP_AFTER (a Go
// duration) after it is called, unless ctx ends first. A server calls it once
// its link is up, with a drop that makes its provider rebuild, as a relay that
// cuts the server's connection does: the WB Stream rebuild the client took
// three minutes to get over in olcrtc#19. An unset, zero or negative value
// drops nothing; so does one that is not a duration, which is logged.
//
// ai-generated: the whole function (olcrtc#19).
func DropProviderAfter(ctx context.Context, drop func()) {
	v := os.Getenv(providerDropEnv)
	if v == "" {
		return
	}
	d, err := time.ParseDuration(v)
	if err != nil {
		logger.Warnf("testhooks: %s=%q ignored: %v", providerDropEnv, v, err)
		return
	}
	if d <= 0 {
		return
	}
	logger.Infof("testhooks: the provider drops in %s", d)
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return
	case <-timer.C:
	}
	logger.Infof("testhooks: dropping the provider")
	drop()
}

// AllowPrivateTargets reports whether OLCRTC_TEST_ALLOW_PRIVATE_TARGETS is
// "1". The gate's local target sets it: its server must reach the gate's
// origin on loopback, a target the egress policy refuses. Anything else,
// unset included, keeps the policy.
//
// ai-generated: the whole function (egress hardening).
func AllowPrivateTargets() bool {
	if os.Getenv(privateTargetsEnv) != "1" {
		return false
	}
	logger.Infof("testhooks: the egress policy is off, private targets allowed")
	return true
}

// jitsiRelayWindowEnv names the variable RelayWindowFixed reads.
const jitsiRelayWindowEnv = "OLCRTC_TEST_JITSI_RELAY_WINDOW"

// RelayWindowFixed is OLCRTC_TEST_JITSI_RELAY_WINDOW as a byte count: a Jitsi
// session then keeps every relay window at that size instead of sizing it per
// leg, which is how the live A/B puts the old 512 KiB window back. Unset, zero
// or not a number gives 0, no fixed window; the last is logged, so a mistyped
// size does not pass for a run of the fixed window.
func RelayWindowFixed() uint64 {
	v := os.Getenv(jitsiRelayWindowEnv)
	if v == "" {
		return 0
	}
	n, err := strconv.ParseUint(v, 10, 64)
	if err != nil {
		logger.Warnf("testhooks: %s=%q ignored: %v", jitsiRelayWindowEnv, v, err)
		return 0
	}
	if n > 0 {
		logger.Infof("testhooks: the Jitsi relay window is fixed at %d bytes", n)
	}
	return n
}

// iceRelayEnv names the variable ICERelayTURNS443 reads.
const iceRelayEnv = "OLCRTC_TEST_ICE_RELAY"

// ICERelayTURNS443 reports whether OLCRTC_TEST_ICE_RELAY is "turns443": a
// Jitsi session then offers only turns:<host>:443 servers and gathers relay
// candidates alone, which is how the live run measures one TURN host over the
// path a TLS-only network leaves. Another non-empty value is logged and
// ignored, so a mistyped mode does not pass for a relay run.
func ICERelayTURNS443() bool {
	v := os.Getenv(iceRelayEnv)
	switch v {
	case "":
		return false
	case "turns443":
		logger.Infof("%s", ICERelayLine)
		return true
	}
	logger.Warnf("testhooks: %s=%q ignored", iceRelayEnv, v)
	return false
}
