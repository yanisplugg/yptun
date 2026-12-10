package dion

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

const theirSample = "H4sIAAAAAAAA/4quVspLzE1VslLKU9JRKk4tLs7Mz4vPTFGyUio2VKqNBQQAAP//GqHfAyAAAAA="

func TestZipRoundTrip(t *testing.T) {
	in := map[string]any{"a": []any{"x", "y"}, "n": 3.0}
	enc, err := zipEncode(in)
	if err != nil {
		t.Fatal(err)
	}
	var out map[string]any
	if err := zipDecode(enc, &out); err != nil {
		t.Fatal(err)
	}
	if mustJSON(t, in) != mustJSON(t, out) {
		t.Fatalf("round trip: %v", out)
	}
	if err := zipDecode("not base64!", &out); err == nil {
		t.Fatal("garbage decoded")
	}
}

func mustJSON(t *testing.T, v any) string {
	t.Helper()
	b, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func TestZipDecodesTheirSample(t *testing.T) {
	var out []map[string]string
	if err := zipDecode(theirSample, &out); err != nil {
		t.Fatal(err)
	}
	if got := mustJSON(t, out); got != `[{"name":"n","session_id":"s1"}]` {
		t.Fatalf("got %s", got)
	}
}

// fake serves one websocket; handle runs after upgrade.
func fake(t *testing.T, handle func(c *websocket.Conn, r *http.Request)) string {
	t.Helper()
	up := websocket.Upgrader{CheckOrigin: func(*http.Request) bool { return true }}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c, err := up.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer func() { _ = c.Close() }()
		handle(c, r)
	}))
	t.Cleanup(srv.Close)
	return "ws" + strings.TrimPrefix(srv.URL, "http")
}

func notice(c *websocket.Conn) {
	_ = c.WriteJSON(map[string]any{"jsonrpc": "2.0", "method": methodConnected})
}

func TestDialWaitsForConnected(t *testing.T) {
	url := fake(t, func(c *websocket.Conn, _ *http.Request) {
		time.Sleep(100 * time.Millisecond)
		notice(c)
		_, _, _ = c.ReadMessage()
	})
	s, err := dialSignal(context.Background(), url, nil)
	if err != nil {
		t.Fatal(err)
	}
	_ = s.close()

	old := connectedWait
	connectedWait = 300 * time.Millisecond
	defer func() { connectedWait = old }()
	silent := fake(t, func(c *websocket.Conn, _ *http.Request) {
		time.Sleep(time.Second)
		_, _, _ = c.ReadMessage()
	})
	if _, err := dialSignal(context.Background(), silent, nil); err == nil {
		t.Fatal("no notice yet dial succeeded")
	}
}

func TestDialSendsChromeIdentity(t *testing.T) {
	got := make(chan http.Header, 1)
	url := fake(t, func(c *websocket.Conn, r *http.Request) {
		got <- r.Header.Clone()
		notice(c)
		_, _, _ = c.ReadMessage()
	})
	s, err := dialSignal(context.Background(), url+"?token=t", nil)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = s.close() }()
	h := <-got
	if !strings.Contains(h.Get("User-Agent"), "Chrome/147") {
		t.Fatalf("user agent %q", h.Get("User-Agent"))
	}
	if h.Get("Origin") != "https://dion.vc" || h.Get("D-Browser-Type") != "Chrome" {
		t.Fatalf("identity: %v", h)
	}
}

func TestEventsDecodeEachServerFrame(t *testing.T) {
	answer, _ := zipEncode(map[string]string{"type": "answer", "sdp": "v=0"})
	spk, _ := zipEncode(map[string]any{
		"speakers":      []map[string]any{{"session_id": "s1", "user_id": "u1", "name": "n1", "cam_state": true, "is_guest": true}},
		"screensharing": map[string]any{"session_id": "s2", "user_id": "u2", "name": "n2"},
	})
	frames := []map[string]any{
		{"method": "server:notify:main:heartbeat"},
		{"method": methodYouJoined, "params": map[string]any{"ice_servers": []map[string]any{
			{"urls": []string{"turn:x:3478"}, "username": "u", "credential": "c"}}}},
		{"method": methodSDPAnswer, "params": map[string]any{"answer": answer}},
		{"method": methodSpeakerJoin, "params": map[string]any{"session_id": "s3", "user_id": "u3", "name": "n3", "cam_state": true}},
		{"method": methodSpeakerLeft, "params": map[string]any{"session_id": "s3"}},
		{"method": "server:something:else", "params": map[string]any{}},
		{"method": methodSpeakersRsp, "params": spk},
		{"method": methodScreenRsp, "error": map[string]any{"code": 105, "message": "Screen sharing not switched on"}},
		{"method": methodYouKicked},
	}
	url := fake(t, func(c *websocket.Conn, _ *http.Request) {
		notice(c)
		for _, f := range frames {
			f["jsonrpc"] = "2.0"
			_ = c.WriteJSON(f)
		}
		_, _, _ = c.ReadMessage()
	})
	s, err := dialSignal(context.Background(), url, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = s.close() }()
	next := func() sigEvent {
		select {
		case ev := <-s.events():
			return ev
		case <-time.After(3 * time.Second):
			t.Fatal("no event")
			return nil
		}
	}
	if ev, ok := next().(youJoined); !ok || len(ev.ICE) != 1 || ev.ICE[0].Username != "u" {
		t.Fatalf("youJoined: %+v", ev)
	}
	if ev, ok := next().(sdpAnswer); !ok || ev.SDP != "v=0" {
		t.Fatalf("sdpAnswer: %+v", ev)
	}
	if ev, ok := next().(speakerJoined); !ok || ev.SessionID != "s3" || !ev.Cam || ev.Name != "n3" {
		t.Fatalf("speakerJoined: %+v", ev)
	}
	if ev, ok := next().(speakerLeft); !ok || ev.SessionID != "s3" {
		t.Fatalf("speakerLeft: %+v", ev)
	}
	ev, ok := next().(speakers)
	if !ok || len(ev.List) != 1 || !ev.List[0].IsGuest || !ev.List[0].Cam || ev.Sharer == nil || ev.Sharer.SessionID != "s2" {
		t.Fatalf("speakers: %+v", ev)
	}
	if ev, ok := next().(subscribeResult); !ok || ev.Code != 105 || ev.RPC != methodScreenRsp {
		t.Fatalf("subscribeResult: %+v", ev)
	}
	if _, ok := next().(kicked); !ok {
		t.Fatal("kicked")
	}
}

func TestEventsNoSharer(t *testing.T) {
	spk, _ := zipEncode(map[string]any{"speakers": []any{}, "screensharing": map[string]any{}})
	ev := decodeFrame(frame{Method: methodSpeakersRsp, Params: json.RawMessage(mustJSON(t, spk))})
	if sp, ok := ev.(speakers); !ok || sp.Sharer != nil {
		t.Fatalf("%+v", ev)
	}
}

func TestSocketCloseIsAnEvent(t *testing.T) {
	url := fake(t, func(c *websocket.Conn, _ *http.Request) { notice(c) })
	s, err := dialSignal(context.Background(), url, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = s.close() }()
	select {
	case ev := <-s.events():
		if _, ok := ev.(closed); !ok {
			t.Fatalf("%T", ev)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("no closed event")
	}
	if _, open := <-s.events(); open {
		t.Fatal("events not closed after closed")
	}
}

func TestSocketLocalCloseDoesNotBlock(t *testing.T) {
	url := fake(t, func(c *websocket.Conn, _ *http.Request) {
		notice(c)
		for range 200 {
			_ = c.WriteJSON(map[string]any{"method": methodYouKicked})
		}
		_, _, _ = c.ReadMessage()
	})
	s, err := dialSignal(context.Background(), url, nil)
	if err != nil {
		t.Fatal(err)
	}
	time.Sleep(200 * time.Millisecond)
	_ = s.close()
	deadline := time.After(3 * time.Second)
	for {
		select {
		case _, ok := <-s.events():
			if !ok {
				return
			}
		case <-deadline:
			t.Fatal("reader stuck after close")
		}
	}
}

func TestRequestsAreJSONRPC(t *testing.T) {
	got := make(chan map[string]any, 32)
	url := fake(t, func(c *websocket.Conn, _ *http.Request) {
		notice(c)
		for {
			var m map[string]any
			if err := c.ReadJSON(&m); err != nil {
				return
			}
			got <- m
		}
	})
	s, err := dialSignal(context.Background(), url, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = s.close() }()
	mid := "1"
	var rep clientStatReport
	rep.ReportTimeUnixMS = 42
	sends := []struct {
		method string
		do     func() error
	}{
		{methodSubscribe, func() error { return s.subscribe("ev", "se") }},
		{methodSDPOffer, func() error {
			return s.sendOffer("env", []transceiverDesc{{TransceiverID: "0"}}, []dataChannelDesc{{ID: 0, Label: "vad"}})
		}},
		{methodCandidates, func() error {
			return s.sendCandidates([]iceCandidate{{Candidate: "candidate:1", SDPMid: &mid}})
		}},
		{methodScreenOn, s.screenShareOn},
		{methodScreenQuality, func() error { return s.screenShareQuality("good") }},
		{methodCamState, s.camOn},
		{methodGetVideo, func() error { return s.getVideoFrom("s", "u", "n", "3") }},
		{methodGetScreen, func() error { return s.getScreenShareFrom("s", "u", "4") }},
		{methodSpeakersState, s.speakersState},
		{methodPCIceStat, s.pcIceStat},
		{methodClientStat, func() error { return s.clientStat(rep) }},
	}
	for _, c := range sends {
		if err := c.do(); err != nil {
			t.Fatalf("%s: %v", c.method, err)
		}
		m := <-got
		if m["jsonrpc"] != "2.0" || m["method"] != c.method || m["params"] == nil {
			t.Fatalf("%s: frame %v", c.method, m)
		}
		if len(m) != 3 || m["jsonrpc"] == nil || m["method"] == nil || m["params"] == nil {
			t.Fatalf("%s: keys %v", c.method, m)
		}
		switch c.method {
		case methodSubscribe:
			p := m["params"].(map[string]any)
			if p["product_version"] != "6.14.0" || p["subscription_version"] != "2.0" || p["event_id"] != "ev" {
				t.Fatalf("subscribe params %v", p)
			}
		case methodPCIceStat:
			if m["params"].(map[string]any)["device"] != "web" {
				t.Fatalf("pc_ice_stat %v", m["params"])
			}
		case methodClientStat:
			var back clientStatReport
			if err := zipDecode(m["params"].(string), &back); err != nil || back.ReportTimeUnixMS != 42 {
				t.Fatalf("client_stat: %v %+v", err, back)
			}
		case methodCandidates:
			var back struct{ Candidates []string }
			if err := zipDecode(m["params"].(string), &back); err != nil || len(back.Candidates) != 1 {
				t.Fatalf("candidates: %v %+v", err, back)
			}
		case methodSpeakersState:
			var back map[string]any
			if err := zipDecode(m["params"].(string), &back); err != nil || back["input_video_quality"] != "auto" {
				t.Fatalf("speakers state: %v", err)
			}
		}
	}
}

func TestSocketCloseReturnsWhileSendIsBlocked(t *testing.T) {
	url := fake(t, func(c *websocket.Conn, _ *http.Request) {
		notice(c)
		time.Sleep(5 * time.Second) // never reads: the client's writes back up
	})
	s, err := dialSignal(context.Background(), url, nil)
	if err != nil {
		t.Fatal(err)
	}
	sent := make(chan error, 1)
	go func() { sent <- s.send("client:test", strings.Repeat("x", 32<<20)) }()
	time.Sleep(300 * time.Millisecond) // let the write fill the socket buffers and block
	done := make(chan struct{})
	go func() { _ = s.close(); close(done) }()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("close() hung behind a stalled write")
	}
	select {
	case err := <-sent:
		if err == nil {
			t.Fatal("blocked send reported success")
		}
	// Marshalling the payload runs before the write and takes seconds on a
	// loaded, race-instrumented runner (3.7 s measured for 64 MiB under three
	// busy loops on one CPU); close releases the write itself within 300 ms.
	// The bound stays under writeWait, so only close can meet it.
	case <-time.After(writeWait - 2*time.Second):
		t.Fatal("blocked send not released by close")
	}
}
