// Package testhooks: the words a tagged build logs that the gate reads. They
// live in a file both builds compile, so the gate's own test binary, built
// without the tag, can name them.
package testhooks

// ICERelayLine is the line a tagged binary logs when OLCRTC_TEST_ICE_RELAY
// turns the relay-only mode on. The gate's S8 counts its relay client's
// cell as crossing the TCP relay leg only when the client's log holds it:
// a child that silently ran without the hook must fail the cell.
const ICERelayLine = "testhooks: ICE is relay-only over turns:443"
