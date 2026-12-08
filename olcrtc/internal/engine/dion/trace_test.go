package dion

import (
	"context"
	"go/ast"
	"go/parser"
	"go/token"
	"log"
	"net/http"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/gorilla/websocket"

	"github.com/openlibrecommunity/olcrtc/internal/logger"
)

// traceSentinels are what no trace line may show: each sits below in a field
// that can hold a room, an event, a secret, an SDP, a candidate, a name or an
// address.
var traceSentinels = []string{"SENTINEL", "203.0.113.7", "v=0", "candidate:"}

func sensitiveParams() map[string]any {
	return map[string]any{
		"session_id": "0123456789abcdef", "transceiver_id": "3", "cam_state": true,
		"slug": "SENTINEL-slug", "event_id": "SENTINEL-event", "url": "https://dion.vc/event/SENTINEL-url",
		"event":        map[string]any{"id": "SENTINEL-event-id", "pin": "SENTINEL-pin", "name": "SENTINEL-event-name"},
		"token":        "SENTINEL-token",
		"access_token": "SENTINEL-access-token", "cookie": "SENTINEL-cookie",
		"ice_servers": []map[string]any{{
			"urls": []string{"turn:203.0.113.7:3478"}, "username": "SENTINEL-ice-user", "credential": "SENTINEL-ice-pass",
		}},
		"sdp": "v=0 SENTINEL-sdp", "answer": "v=0 SENTINEL-answer", "offer": "v=0 SENTINEL-offer",
		"candidate":  "candidate:1 1 udp 2122260223 203.0.113.7 50000 typ host",
		"candidates": []string{"candidate:SENTINEL"},
		"name":       "SENTINEL-name", "username": "SENTINEL-username", "user_id": "SENTINEL-user-id",
		"address": "203.0.113.7", "ip": "203.0.113.7", "host": "SENTINEL-host",
	}
}

// packageMethods is every method constant signal.go declares, read from the
// source, so a frame type added later is held to the same rule.
func packageMethods(t *testing.T) []string {
	t.Helper()
	file, err := parser.ParseFile(token.NewFileSet(), "signal.go", nil, 0)
	if err != nil {
		t.Fatal(err)
	}
	var out []string
	ast.Inspect(file, func(n ast.Node) bool {
		vs, ok := n.(*ast.ValueSpec)
		if !ok {
			return true
		}
		for i, name := range vs.Names {
			if !strings.HasPrefix(name.Name, "method") || i >= len(vs.Values) {
				continue
			}
			if lit, ok := vs.Values[i].(*ast.BasicLit); ok && lit.Kind == token.STRING {
				v, uerr := strconv.Unquote(lit.Value)
				if uerr != nil {
					t.Fatal(uerr)
				}
				out = append(out, v)
			}
		}
		return true
	})
	if len(out) < 20 {
		t.Fatalf("read %d method constants from signal.go", len(out))
	}
	return out
}

// debugLog turns the debug switch on (or leaves it off) and captures the
// process log for the test.
func debugLog(t *testing.T, on bool) *lockedBuffer {
	t.Helper()
	var buf lockedBuffer
	old := log.Writer()
	log.SetOutput(&buf)
	logger.SetVerbose(on)
	t.Cleanup(func() {
		logger.SetVerbose(false)
		log.SetOutput(old)
	})
	return &buf
}

// The trace's own prefixes, spelled out so the test reads the lines as they are.
const (
	lineIn  = "dion: sig in "
	lineOut = "dion: sig out "
)

func traceLines(buf *lockedBuffer, prefix string) []string {
	var out []string
	for _, line := range strings.Split(buf.String(), "\n") {
		if strings.Contains(line, prefix) {
			out = append(out, line)
		}
	}
	return out
}

func TestTraceShowsNoSensitiveField(t *testing.T) {
	buf := debugLog(t, true)
	methods := append(packageMethods(t), "server:new_notice", "server:response:new_answer")
	spk, _ := zipEncode(map[string]any{
		"speakers": []map[string]any{
			{"session_id": "aaaaaaaa-1111", "user_id": "SENTINEL-u1", "name": "SENTINEL-n1", "cam_state": true},
			{"session_id": "bbbbbbbb-2222", "user_id": "SENTINEL-u2", "name": "SENTINEL-n2", "cam_state": false},
		},
		"screensharing": map[string]any{"session_id": "bbbbbbbb-2222", "user_id": "SENTINEL-u2", "name": "SENTINEL-n2"},
	})
	in := make([]map[string]any, 0, 2*len(methods)+1)
	for _, m := range methods {
		in = append(in,
			map[string]any{"method": m, "params": sensitiveParams()},
			map[string]any{"method": m, "params": sensitiveParams(), "error": map[string]any{"code": 104, "message": "Media error"}})
	}
	in = append(in, map[string]any{"method": methodSpeakersRsp, "params": spk})
	sent := make(chan struct{})
	url := fake(t, func(c *websocket.Conn, _ *http.Request) {
		notice(c)
		for _, f := range in {
			f["jsonrpc"] = "2.0"
			_ = c.WriteJSON(f)
		}
		close(sent)
		for {
			if _, _, err := c.ReadMessage(); err != nil {
				return
			}
		}
	})
	s, err := dialSignal(context.Background(), url, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = s.close() }()
	go func() { // drained so the reader never blocks
		for ev := range s.events() {
			_ = ev
		}
	}()
	<-sent
	var sends int
	do := func(err error) {
		if err != nil {
			t.Fatal(err)
		}
		sends++
	}
	for _, m := range methods {
		do(s.send(m, sensitiveParams()))
	}
	do(s.subscribe("SENTINEL-event", "0123456789abcdef"))
	do(s.sendOffer("v=0 SENTINEL-envelope", []transceiverDesc{{TransceiverID: "0", SessionID: "SENTINEL-s"}}, dataChannels))
	do(s.sendCandidates([]iceCandidate{{Candidate: "candidate:1 1 udp 2122260223 203.0.113.7 50000 typ host"}}))
	do(s.getVideoFrom("0123456789abcdef", "SENTINEL-user", "SENTINEL-name", "3"))
	do(s.getScreenShareFrom("0123456789abcdef", "SENTINEL-user", "14"))

	within(t, 5*time.Second, "a line per frame in", func() bool {
		return len(traceLines(buf, lineIn)) == len(in)+1
	})
	if n := len(traceLines(buf, lineOut)); n != sends {
		t.Fatalf("%d lines for %d frames out", n, sends)
	}
	for _, line := range strings.Split(buf.String(), "\n") {
		for _, bad := range traceSentinels {
			if strings.Contains(line, bad) {
				t.Errorf("a trace line shows %q: %s", bad, line)
			}
		}
	}
	want := map[string]string{
		// A frame type the package does not know shows its method and the named fields only.
		"server:new_notice":   "dion: sig in server:new_notice session=01234567 slot=3 cam=true",
		"server:new_answer":   `dion: sig in server:response:new_answer code=104 msg="Media error" session=01234567 slot=3 cam=true`,
		"the speakers answer": "dion: sig in server:response:conf_speakers_state_zip code=0 listed=2 cam=1 sharer=bbbbbbbb",
		"a camera request":    "dion: sig out client:request:get_video_from_user kind=camera session=01234567 slot=3",
		"a screen request":    "dion: sig out client:request:get_screensharing_from_user kind=screen session=01234567 slot=14",
	}
	for what, line := range want {
		if !strings.Contains(buf.String(), line+"\n") {
			t.Errorf("no line for %s: want %q", what, line)
		}
	}
}

// A server's join, traced: the screen share switched on and refused under
// DION's own answer name, the speakers answer naming this join, the camera
// asked for and answered, and its track.
func TestTraceFollowsAServerJoin(t *testing.T) {
	buf := debugLog(t, true)
	fast(t)
	f := newFakeDion(t)
	f.relayMid = "1"
	f.switchErr = 1
	f.speakers = func(me string) map[string]any {
		return map[string]any{
			"speakers": []map[string]any{
				{"session_id": me, "user_id": "u-me", "name": "srv", "cam_state": false},
				{"session_id": "guest-0123456789", "user_id": "u-guest", "name": "ph", "cam_state": true},
			},
			"screensharing": map[string]any{"session_id": me, "user_id": "u-me", "name": "srv"},
		}
	}
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	var on atomic.Bool
	on.Store(true)
	pump(t, f, &on)
	for _, line := range []string{
		"dion: sig in server:notify:main:connected",
		"dion: sig out client:request:screensharing_switch_on",
		`dion: sig in server:response:your_screensharing_switch_on code=105 msg="Screen sharing not switched on"`,
		"dion: sig in server:response:conf_speakers_state_zip code=0 listed=2 cam=1 sharer=me",
		"dion: sig out client:request:get_video_from_user kind=camera session=guest-01 slot=1",
		"dion: sig in server:response:get_video_from_user code=0 session=guest-01 slot=1",
		"dion: remote track kind=video mid=1 codec=video/VP8 ssrc=",
	} {
		within(t, 5*time.Second, line, func() bool { return strings.Contains(buf.String(), line) })
	}
}

func TestTraceSilentWithoutDebug(t *testing.T) {
	buf := debugLog(t, false)
	fast(t)
	f := newFakeDion(t)
	f.relayMid = "1"
	f.speakers = screenSpeakers
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	var on atomic.Bool
	on.Store(true)
	pump(t, f, &on)
	within(t, 5*time.Second, "the camera asked for", func() bool { return f.count(methodGetVideo) > 0 })
	time.Sleep(10 * screenRetry)
	for _, p := range []string{"dion: sig ", "dion: remote track"} {
		if n := len(traceLines(buf, p)); n != 0 {
			t.Fatalf("%d %q lines with debug off", n, p)
		}
	}
}
