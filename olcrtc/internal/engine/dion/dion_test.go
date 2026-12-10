package dion

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/gorilla/websocket"
	"github.com/pion/interceptor"
	"github.com/pion/rtp"
	"github.com/pion/webrtc/v4"
	"github.com/pion/webrtc/v4/pkg/media"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

const (
	testEvent = "ev-0001"
	testSlug  = "abc-def-ghi"
	// dionSwitchOnAnswer is the answer to screensharing_switch_on as DION
	// names it, spelled out here so the fake does not follow the package's
	// constant.
	dionSwitchOnAnswer = "server:response:your_screensharing_switch_on"
)

type rec struct {
	at     time.Time
	method string
	params json.RawMessage
}

// fakeDion stands in for DION: the connect/wss call, the signalling socket and,
// on the media side, a real pion answerer on loopback.
type fakeDion struct {
	t   *testing.T
	srv *httptest.Server

	mu        sync.Mutex
	wss       []wssReq
	wssStatus int // when set, connect/wss answers it
	frames    []rec
	conn      *websocket.Conn
	writeMu   sync.Mutex
	session   string
	pcs       []*webrtc.PeerConnection

	// speakers is the body conf_speakers_state_zip is answered with; nil = no answer.
	speakers func(me string) map[string]any
	// screenCodes is the code each get_screensharing_from_user is answered with
	// in turn (the last repeats); empty = 0.
	screenCodes []int
	screenSeen  int
	// a code of -1 above means no answer at all.
	// speakersSkip is how many speakers-state requests go unanswered.
	speakersSkip  int
	speakersAsked int
	// videoBare is how many get_video_from_user are refused by an error frame without params.
	videoBare int
	// switchErr is how many screensharing_switch_on are answered with an error.
	switchErr  int
	closeCodes []int
	// relayMid is the slot the fake's media side sends a VP8 track into.
	relayMid string
	relay    *webrtc.TrackLocalStaticRTP

	publishedMid chan string
	offers       []string
	ended        chan struct{}
}

type wssReq struct {
	auth, session, ua, origin, ctype string
}

func newFakeDion(t *testing.T) *fakeDion {
	t.Helper()
	f := &fakeDion{t: t, publishedMid: make(chan string, 8), ended: make(chan struct{}, 8)}
	rel, err := webrtc.NewTrackLocalStaticRTP(
		webrtc.RTPCodecCapability{MimeType: webrtc.MimeTypeVP8, ClockRate: 90000}, "relay-video", "relay")
	if err != nil {
		t.Fatal(err)
	}
	f.relay = rel
	up := websocket.Upgrader{CheckOrigin: func(*http.Request) bool { return true }}
	mux := http.NewServeMux()
	mux.HandleFunc("/conference/v1/connect/wss", func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			SessionID string `json:"session_id"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		f.mu.Lock()
		f.wss = append(f.wss, wssReq{
			auth: r.Header.Get("Authorization"), session: body.SessionID, ua: r.Header.Get("User-Agent"),
			origin: r.Header.Get("Origin"), ctype: r.Header.Get("Content-Type"),
		})
		status := f.wssStatus
		f.mu.Unlock()
		if status != 0 {
			w.WriteHeader(status)
			_, _ = io.WriteString(w, `{"error":"no"}`)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]string{"url": "ws" + strings.TrimPrefix(f.srv.URL, "http") + "/ws?token=x"})
	})
	mux.HandleFunc("/ws", func(w http.ResponseWriter, r *http.Request) {
		c, err := up.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		f.serveSocket(c)
	})
	f.srv = httptest.NewServer(mux)
	t.Cleanup(func() {
		f.srv.Close()
		f.mu.Lock()
		defer f.mu.Unlock()
		for _, pc := range f.pcs {
			_ = pc.Close()
		}
	})
	return f
}

func (f *fakeDion) config(serverSide bool) engine.Config {
	return engine.Config{
		URL: "https://dion.vc/event/" + testSlug, Token: "tok1", ServerSide: serverSide,
		Extra: map[string]string{"event_id": testEvent, "slug": testSlug, "api": f.srv.URL},
		Refresh: func(context.Context) (engine.Credentials, error) {
			return engine.Credentials{
				URL: "https://dion.vc/event/" + testSlug, Token: "tok2",
				Extra: map[string]string{"event_id": testEvent, "slug": testSlug, "api": f.srv.URL},
			}, nil
		},
	}
}

func (f *fakeDion) push(c *websocket.Conn, method string, params any) {
	f.writeMu.Lock()
	defer f.writeMu.Unlock()
	_ = c.WriteJSON(map[string]any{"jsonrpc": "2.0", "method": method, "params": params})
}

// send is a server frame to the newest socket.
func (f *fakeDion) send(method string, params any) {
	f.mu.Lock()
	c := f.conn
	f.mu.Unlock()
	if c != nil {
		f.push(c, method, params)
	}
}

func (f *fakeDion) sendError(c *websocket.Conn, method string, code int, params any) {
	f.writeMu.Lock()
	defer f.writeMu.Unlock()
	_ = c.WriteJSON(map[string]any{
		"jsonrpc": "2.0", "method": method, "params": params,
		"error": map[string]any{"code": code, "message": "Screen sharing not switched on"},
	})
}

func (f *fakeDion) dropSocket() {
	f.mu.Lock()
	c := f.conn
	f.mu.Unlock()
	if c != nil {
		_ = c.Close()
	}
}

func (f *fakeDion) serveSocket(c *websocket.Conn) {
	defer func() { _ = c.Close() }()
	f.mu.Lock()
	f.conn = c
	f.mu.Unlock()
	f.writeMu.Lock()
	_ = c.WriteJSON(map[string]any{"jsonrpc": "2.0", "method": methodConnected})
	f.writeMu.Unlock()
	var pc *webrtc.PeerConnection
	for {
		var m struct {
			Method string          `json:"method"`
			Params json.RawMessage `json:"params"`
		}
		if err := c.ReadJSON(&m); err != nil {
			var ce *websocket.CloseError
			if errors.As(err, &ce) {
				f.mu.Lock()
				f.closeCodes = append(f.closeCodes, ce.Code)
				f.mu.Unlock()
			}
			return
		}
		f.mu.Lock()
		f.frames = append(f.frames, rec{at: time.Now(), method: m.Method, params: m.Params})
		f.mu.Unlock()
		switch m.Method {
		case methodSubscribe:
			var p struct {
				Conf string `json:"conf_user_session_id"`
			}
			_ = json.Unmarshal(m.Params, &p)
			f.mu.Lock()
			f.session = p.Conf
			f.mu.Unlock()
			f.push(c, methodYouJoined, map[string]any{"ice_servers": []any{}})
		case methodSDPOffer:
			pc = f.answer(c, m.Params)
		case methodCandidates:
			f.takeCandidates(pc, m.Params)
		case methodScreenOn:
			f.mu.Lock()
			bad := f.switchErr > 0
			if bad {
				f.switchErr--
			}
			f.mu.Unlock()
			if bad {
				f.sendError(c, dionSwitchOnAnswer, 105, nil)
			}
		case methodSpeakersState:
			f.mu.Lock()
			fn, me := f.speakers, f.session
			f.speakersAsked++
			skip := f.speakersAsked <= f.speakersSkip
			f.mu.Unlock()
			if fn != nil && !skip {
				enc, _ := zipEncode(fn(me))
				f.push(c, methodSpeakersRsp, enc)
			}
		case methodGetScreen:
			var p struct {
				Session string `json:"session_id"`
				Mid     string `json:"transceiver_id"`
			}
			_ = json.Unmarshal(m.Params, &p)
			f.mu.Lock()
			code := 0
			if len(f.screenCodes) > 0 {
				code = f.screenCodes[min(f.screenSeen, len(f.screenCodes)-1)]
			}
			f.screenSeen++
			f.mu.Unlock()
			reply := map[string]any{"session_id": p.Session, "transceiver_id": p.Mid}
			if code < 0 {
				continue
			}
			if code != 0 {
				f.sendError(c, methodScreenRsp, code, reply)
			} else {
				f.push(c, methodScreenRsp, reply)
			}
		case methodGetVideo:
			var p struct {
				Session string `json:"session_id"`
				Mid     string `json:"transceiver_id"`
			}
			_ = json.Unmarshal(m.Params, &p)
			f.mu.Lock()
			bare := f.videoBare > 0
			if bare {
				f.videoBare--
			}
			f.mu.Unlock()
			if bare {
				f.sendError(c, methodVideoRsp, 500, nil)
				continue
			}
			f.push(c, methodVideoRsp, map[string]any{"session_id": p.Session, "transceiver_id": p.Mid})
		}
	}
}

func (f *fakeDion) answer(c *websocket.Conn, raw json.RawMessage) *webrtc.PeerConnection {
	var p sdpOfferParams
	if err := json.Unmarshal(raw, &p); err != nil {
		f.t.Error(err)
		return nil
	}
	var env sdpEnvelope
	if err := zipDecode(p.Offer, &env); err != nil {
		f.t.Error(err)
		return nil
	}
	f.mu.Lock()
	f.offers = append(f.offers, env.SDP)
	f.mu.Unlock()

	me := &webrtc.MediaEngine{}
	if err := me.RegisterDefaultCodecs(); err != nil {
		f.t.Error(err)
	}
	ir := &interceptor.Registry{}
	if err := webrtc.RegisterDefaultInterceptors(me, ir); err != nil {
		f.t.Error(err)
	}
	se := webrtc.SettingEngine{}
	se.SetNetworkTypes([]webrtc.NetworkType{webrtc.NetworkTypeUDP4})
	se.SetIncludeLoopbackCandidate(true)
	pc, err := webrtc.NewAPI(webrtc.WithMediaEngine(me), webrtc.WithInterceptorRegistry(ir), webrtc.WithSettingEngine(se)).
		NewPeerConnection(webrtc.Configuration{})
	if err != nil {
		f.t.Error(err)
		return nil
	}
	f.mu.Lock()
	f.pcs = append(f.pcs, pc)
	f.mu.Unlock()
	pc.OnTrack(func(track *webrtc.TrackRemote, recv *webrtc.RTPReceiver) {
		if track.Kind() != webrtc.RTPCodecTypeVideo {
			return
		}
		for _, tr := range pc.GetTransceivers() {
			if tr.Receiver() == recv {
				select {
				case f.publishedMid <- tr.Mid():
				default:
				}
			}
		}
		for {
			if _, _, rerr := track.ReadRTP(); rerr != nil {
				return
			}
		}
	})
	pc.OnConnectionStateChange(func(s webrtc.PeerConnectionState) {
		if s == webrtc.PeerConnectionStateFailed || s == webrtc.PeerConnectionStateClosed {
			select {
			case f.ended <- struct{}{}:
			default:
			}
		}
	})
	if err = pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeOffer, SDP: env.SDP}); err != nil {
		f.t.Errorf("offer refused: %v", err)
		return nil
	}
	if f.relayMid != "" {
		for _, tr := range pc.GetTransceivers() {
			if tr.Mid() == f.relayMid {
				sender, serr := webrtc.NewAPI(webrtc.WithMediaEngine(me)).NewRTPSender(f.relay, tr.Receiver().Transport())
				if serr == nil {
					_ = tr.SetSender(sender, f.relay)
				}
			}
		}
	}
	ans, err := pc.CreateAnswer(nil)
	if err != nil {
		f.t.Error(err)
		return nil
	}
	gathered := webrtc.GatheringCompletePromise(pc)
	if err := pc.SetLocalDescription(ans); err != nil {
		f.t.Error(err)
		return nil
	}
	<-gathered
	enc, _ := zipEncode(sdpEnvelope{Type: "answer", SDP: pc.LocalDescription().SDP})
	f.push(c, methodSDPAnswer, map[string]any{"answer": enc})
	return pc
}

func (f *fakeDion) takeCandidates(pc *webrtc.PeerConnection, raw json.RawMessage) {
	if pc == nil {
		return
	}
	var enc string
	if json.Unmarshal(raw, &enc) != nil {
		return
	}
	var body struct {
		Candidates []string `json:"candidates"`
	}
	if zipDecode(enc, &body) != nil {
		return
	}
	for _, c := range body.Candidates {
		plain, err := base64.StdEncoding.DecodeString(c)
		if err != nil {
			continue
		}
		var init webrtc.ICECandidateInit
		if json.Unmarshal(plain, &init) == nil {
			_ = pc.AddICECandidate(init)
		}
	}
}

func (f *fakeDion) count(method string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	n := 0
	for _, r := range f.frames {
		if r.method == method {
			n++
		}
	}
	return n
}

func (f *fakeDion) all(method string) []rec {
	f.mu.Lock()
	defer f.mu.Unlock()
	var out []rec
	for _, r := range f.frames {
		if r.method == method {
			out = append(out, r)
		}
	}
	return out
}

func (f *fakeDion) index(method string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	for i, r := range f.frames {
		if r.method == method {
			return i
		}
	}
	return -1
}

func (f *fakeDion) wssCount() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.wss)
}

func (f *fakeDion) joined(session string, cam bool) {
	f.send(methodSpeakerJoin, map[string]any{
		"session_id": session, "user_id": "u-" + session, "name": "n-" + session, "cam_state": cam,
	})
}

func within(t *testing.T, d time.Duration, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(d)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("not within %s: %s", d, what)
}

// fast shortens every timer the engine waits on.
func fast(t *testing.T) {
	t.Helper()
	oa, os, oe, ob := speakersAfterICE, statFirst, statEvery, screenRetry
	speakersAfterICE, statFirst, statEvery, screenRetry = 20*time.Millisecond, 40*time.Millisecond, 80*time.Millisecond, 50*time.Millisecond
	t.Cleanup(func() { speakersAfterICE, statFirst, statEvery, screenRetry = oa, os, oe, ob })
}

func newSession(t *testing.T, cfg engine.Config) (*Session, *webrtc.TrackLocalStaticSample) {
	t.Helper()
	sess, err := New(context.Background(), cfg)
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	s, ok := sess.(*Session)
	if !ok {
		t.Fatalf("New returned %T", sess)
	}
	t.Cleanup(func() { _ = s.Close() })
	track, err := webrtc.NewTrackLocalStaticSample(
		webrtc.RTPCodecCapability{MimeType: s.VideoCodec(), ClockRate: 90000}, "video", "olcrtc")
	if err != nil {
		t.Fatal(err)
	}
	if err := s.AddVideoTrack(track); err != nil {
		t.Fatal(err)
	}
	return s, track
}

func connect(t *testing.T, s *Session) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if err := s.Connect(ctx); err != nil {
		t.Fatalf("Connect: %v", err)
	}
}

// publish writes VP8 samples until the test ends.
func publish(t *testing.T, track *webrtc.TrackLocalStaticSample) {
	t.Helper()
	stop := make(chan struct{})
	t.Cleanup(func() { close(stop) })
	go func() {
		for {
			select {
			case <-stop:
				return
			case <-time.After(20 * time.Millisecond):
				_ = track.WriteSample(media.Sample{Data: []byte{0x10, 0x02, 0x00, 0x9d, 0x01, 0x2a, 0x40, 0x01}, Duration: 20 * time.Millisecond})
			}
		}
	}()
}

func screenSpeakers(me string) map[string]any {
	_ = me
	return map[string]any{
		"speakers": []map[string]any{
			{"session_id": "s-server", "user_id": "u-server", "name": "srv", "cam_state": false, "is_guest": true},
			{"session_id": "s-phone", "user_id": "u-phone", "name": "ph", "cam_state": true, "is_guest": true},
		},
		"screensharing": map[string]any{"session_id": "s-server", "user_id": "u-server", "name": "srv"},
	}
}

func mediaSections(sdp string) []string {
	sections := strings.Split(sdp, "\r\nm=")[1:]
	out := make([]string, 0, len(sections))
	for _, section := range sections {
		kind, _, _ := strings.Cut(section, " ")
		direction := "?"
		for _, d := range []string{"sendrecv", "sendonly", "recvonly", "inactive"} {
			if strings.Contains(section, "\r\na="+d) {
				direction = d
			}
		}
		out = append(out, kind+" "+direction)
	}
	return out
}

func TestEngineContract(t *testing.T) {
	sess, err := New(context.Background(), engine.Config{Extra: map[string]string{"event_id": testEvent}})
	if err != nil {
		t.Fatal(err)
	}
	if sel, ok := sess.(engine.VideoCodecSelector); !ok || sel.VideoCodec() != webrtc.MimeTypeVP8 {
		t.Fatal("the engine must name VP8")
	}
	if _, ok := sess.(engine.KeyframeRequestSource); !ok {
		t.Fatal("no keyframe request source")
	}
	if _, ok := sess.(engine.VideoTrackCapable); !ok {
		t.Fatal("not video capable")
	}
	if err := sess.Send([]byte("x")); err == nil {
		t.Fatal("Send must be refused: the payload rides the video transport")
	}
}

func TestOfferHasDionLayout(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(false))
	connect(t, s)

	f.mu.Lock()
	offer := f.offers[0]
	f.mu.Unlock()
	want := []string{
		"video recvonly", "video recvonly", "video recvonly", "video recvonly", "video recvonly",
		"video recvonly", "video recvonly", "video recvonly", "video recvonly",
		"audio recvonly", "audio sendonly", "audio sendonly", "video sendonly", "video sendonly",
		"video recvonly", "video recvonly", "video recvonly",
	}
	got := mediaSections(offer)
	if len(got) != 18 || strings.Join(got[:17], ", ") != strings.Join(want, ", ") || !strings.HasPrefix(got[17], "application") {
		t.Fatalf("sections:\n %v\nwant 17 lines then application:\n %v", got, want)
	}

	var p sdpOfferParams
	if err := json.Unmarshal(f.all(methodSDPOffer)[0].params, &p); err != nil {
		t.Fatal(err)
	}
	labels := make([]string, 0, 5)
	for _, d := range p.Datachannels {
		labels = append(labels, fmt.Sprintf("%d:%s", d.ID, d.Label))
	}
	if strings.Join(labels, ",") != "0:vad,1:stats,2:speed,3:video_quality,4:media_messages" {
		t.Fatalf("datachannels %v", labels)
	}
	dirs := []string{
		"RecvOnly", "RecvOnly", "RecvOnly", "RecvOnly", "RecvOnly", "RecvOnly", "RecvOnly", "RecvOnly", "RecvOnly",
		"RecvOnly", "SendOnly", "SendOnly", "SendOnly", "SendOnly", "RecvOnly", "RecvOnly", "RecvOnly",
	}
	ctypes := map[int]string{9: "Audio", 10: "Audio", 11: "AudioScreenSharing", 13: "ScreenSharing", 14: "ScreenSharing", 16: "Padding"}
	if len(p.Transceivers) != 17 {
		t.Fatalf("%d transceivers", len(p.Transceivers))
	}
	for i, tr := range p.Transceivers {
		ct := ctypes[i]
		if ct == "" {
			ct = "Video"
		}
		if tr.TransceiverID != strconv.Itoa(i) || tr.Direction != dirs[i] || tr.Ctype != ct || tr.SessionID != "" {
			t.Errorf("transceiver %d: %+v want dir %s ctype %s", i, tr, dirs[i], ct)
		}
	}
	if strings.Contains(offer, "H264") || strings.Contains(offer, "VP9") {
		t.Error("the offer names a codec other than VP8")
	}
	// The connect/wss call carries the identity, the bearer and a json body.
	f.mu.Lock()
	w := f.wss[0]
	f.mu.Unlock()
	if w.auth != "Bearer tok1" || w.ctype != "application/json" || w.origin != "https://dion.vc" ||
		!strings.Contains(w.ua, "Chrome/147") || w.session == "" {
		t.Fatalf("connect/wss: %+v", w)
	}
	f.mu.Lock()
	me := f.session
	f.mu.Unlock()
	if me != w.session {
		t.Fatalf("subscribed as %q, connected as %q", me, w.session)
	}
}

func TestServerPublishesScreenShareAndPullsCameras(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.relayMid = "1"
	s, track := newSession(t, f.config(true))
	remote := make(chan *webrtc.TrackRemote, 4)
	s.SetVideoTrackHandler(func(tr *webrtc.TrackRemote, _ *webrtc.RTPReceiver) { remote <- tr })
	connect(t, s)
	publish(t, track)

	select {
	case mid := <-f.publishedMid:
		if mid != "13" {
			t.Fatalf("the track went out on mid %s, want 13", mid)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the fake never saw the published track")
	}
	within(t, 5*time.Second, "screensharing_switch_on", func() bool { return f.count(methodScreenOn) == 1 })
	within(t, 5*time.Second, "quality", func() bool { return f.count(methodScreenQuality) == 1 })
	var q struct {
		Quality string `json:"quality"`
	}
	_ = json.Unmarshal(f.all(methodScreenQuality)[0].params, &q)
	if q.Quality != "good" {
		t.Fatalf("quality %q", q.Quality)
	}
	if f.index(methodScreenOn) < f.index(methodCandidates) || f.index(methodScreenOn) < f.index(methodSDPOffer) {
		t.Error("the screen share was switched on before the offer and candidates went out")
	}
	if f.count(methodCamState) != 0 {
		t.Error("the server switched a camera on")
	}

	f.joined("s-p1", true)
	f.joined("s-p2", true)
	within(t, 5*time.Second, "two get_video_from_user", func() bool { return f.count(methodGetVideo) == 2 })
	got := map[string]string{}
	for _, r := range f.all(methodGetVideo) {
		var m map[string]string
		_ = json.Unmarshal(r.params, &m)
		got[m["session_id"]] = m["transceiver_id"]
		if m["user_id"] != "u-"+m["session_id"] || m["username"] != "n-"+m["session_id"] {
			t.Errorf("subscription names the wrong user: %v", m)
		}
	}
	if got["s-p1"] != "1" || got["s-p2"] != "2" {
		t.Fatalf("slots %v", got)
	}

	within(t, 10*time.Second, "the relayed VP8 reaching the handler", func() bool {
		_ = f.relay.WriteRTP(&rtp.Packet{
			Header:  rtp.Header{Version: 2, PayloadType: 96, SequenceNumber: uint16(time.Now().UnixNano()), Timestamp: 1}, //nolint:gosec // any number
			Payload: []byte{0x10, 0x02, 0x00, 0x9d, 0x01, 0x2a, 0x40, 0x01},
		})
		select {
		case tr := <-remote:
			return strings.EqualFold(tr.Codec().MimeType, webrtc.MimeTypeVP8)
		default:
			return false
		}
	})
}

func TestServerTenthCameraHasNoSlot(t *testing.T) {
	fast(t)
	var buf lockedBuffer
	old := log.Writer()
	log.SetOutput(&buf)
	t.Cleanup(func() { log.SetOutput(old) })

	f := newFakeDion(t)
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	for i := range 10 {
		f.joined(fmt.Sprintf("s-%d", i), true)
	}
	within(t, 5*time.Second, "nine subscriptions", func() bool { return f.count(methodGetVideo) == 9 })
	time.Sleep(200 * time.Millisecond)
	if f.count(methodGetVideo) != 9 {
		t.Fatalf("%d subscriptions", f.count(methodGetVideo))
	}
	mids := make([]string, 0, 9)
	for _, r := range f.all(methodGetVideo) {
		var m map[string]string
		_ = json.Unmarshal(r.params, &m)
		mids = append(mids, m["transceiver_id"])
	}
	if strings.Join(mids, ",") != "1,2,3,4,5,6,7,8,0" {
		t.Fatalf("mids %v", mids)
	}
	if n := strings.Count(buf.String(), "dion: no camera slot for peer"); n != 1 {
		t.Fatalf("%d log lines about the tenth peer:\n%s", n, buf.String())
	}

	// A slot frees on speakerLeft and goes to the one that waited.
	f.send(methodSpeakerLeft, map[string]any{"session_id": "s-3"})
	within(t, 5*time.Second, "the waiting peer gets the freed slot", func() bool { return f.count(methodGetVideo) == 10 })
	var last map[string]string
	rs := f.all(methodGetVideo)
	_ = json.Unmarshal(rs[len(rs)-1].params, &last)
	if last["session_id"] != "s-9" || last["transceiver_id"] != "4" {
		t.Fatalf("freed slot went to %v", last)
	}
}

type lockedBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (l *lockedBuffer) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.Write(p)
}

func (l *lockedBuffer) String() string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.String()
}

func TestClientSubscribesToTheScreenShareOnly(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = screenSpeakers
	s, track := newSession(t, f.config(false))
	connect(t, s)
	publish(t, track)

	within(t, 5*time.Second, "the screen share subscription", func() bool { return f.count(methodGetScreen) >= 1 })
	time.Sleep(200 * time.Millisecond)
	if f.count(methodGetScreen) != 1 {
		t.Fatalf("%d screen share requests", f.count(methodGetScreen))
	}
	var m map[string]string
	_ = json.Unmarshal(f.all(methodGetScreen)[0].params, &m)
	if m["session_id"] != "s-server" || m["transceiver_id"] != "14" || m["user_id"] != "u-server" {
		t.Fatalf("subscription %v", m)
	}
	if f.count(methodGetVideo) != 0 {
		t.Fatal("the client pulled a camera")
	}
	within(t, 5*time.Second, "cam_state_change", func() bool { return f.count(methodCamState) == 1 })
	var cs struct {
		State bool `json:"state"`
	}
	_ = json.Unmarshal(f.all(methodCamState)[0].params, &cs)
	if !cs.State {
		t.Fatal("cam_state_change false")
	}
	if f.count(methodScreenOn) != 0 {
		t.Fatal("the client switched a screen share on")
	}
	select {
	case mid := <-f.publishedMid:
		if mid != "12" {
			t.Fatalf("the track went out on mid %s, want 12", mid)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the fake never saw the published track")
	}
}

func TestClientAsksSpeakersStateAfterICE(t *testing.T) {
	fast(t)
	speakersAfterICE = 300 * time.Millisecond
	f := newFakeDion(t)
	f.speakers = screenSpeakers
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	time.Sleep(100 * time.Millisecond)
	if f.count(methodSpeakersState) != 0 {
		t.Fatal("speakers state asked before the media had time to come up")
	}
	within(t, 5*time.Second, "speakers state", func() bool { return f.count(methodSpeakersState) >= 1 })
}

func TestClientRetriesScreenShareUntilOn(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = screenSpeakers
	f.screenCodes = []int{105, 105, 0}
	s, _ := newSession(t, f.config(false))
	connect(t, s)

	within(t, 5*time.Second, "three requests", func() bool { return f.count(methodGetScreen) >= 3 })
	rs := f.all(methodGetScreen)
	for i := 1; i < 3; i++ {
		if gap := rs[i].at.Sub(rs[i-1].at); gap < screenRetry-10*time.Millisecond {
			t.Errorf("retry %d came after %s, want about %s", i, gap, screenRetry)
		}
	}
	time.Sleep(4 * screenRetry)
	if f.count(methodGetScreen) != 3 {
		t.Fatalf("%d requests after success", f.count(methodGetScreen))
	}
	if f.count(methodSpeakersState) < 3 {
		t.Errorf("a 105 must ask speakers state again: %d asks", f.count(methodSpeakersState))
	}
}

func TestClientRetryStopsWhenTheSharerLeaves(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = screenSpeakers
	f.screenCodes = []int{105}
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "two requests", func() bool { return f.count(methodGetScreen) >= 2 })
	f.mu.Lock()
	f.speakers = func(string) map[string]any { return map[string]any{"speakers": []any{}} }
	f.mu.Unlock()
	f.send(methodSpeakerLeft, map[string]any{"session_id": "s-server"})
	time.Sleep(2 * screenRetry)
	n := f.count(methodGetScreen)
	time.Sleep(6 * screenRetry)
	if f.count(methodGetScreen) != n {
		t.Fatal("still retrying for a session that left")
	}
}

func TestClientFollowsARestartedServer(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	var mu sync.Mutex
	sharer := "s-server"
	f.speakers = func(string) map[string]any {
		mu.Lock()
		defer mu.Unlock()
		return map[string]any{
			"speakers":      []map[string]any{{"session_id": sharer, "user_id": "u-" + sharer, "name": "srv"}},
			"screensharing": map[string]any{"session_id": sharer, "user_id": "u-" + sharer},
		}
	}
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "first subscription", func() bool { return f.count(methodGetScreen) == 1 })
	mu.Lock()
	sharer = "s-server-2"
	mu.Unlock()
	f.send(methodSpeakerLeft, map[string]any{"session_id": "s-server"})
	f.joined("s-server-2", false)
	within(t, 5*time.Second, "the new server subscribed", func() bool { return f.count(methodGetScreen) == 2 })
	var m map[string]string
	_ = json.Unmarshal(f.all(methodGetScreen)[1].params, &m)
	if m["session_id"] != "s-server-2" || m["transceiver_id"] != "14" {
		t.Fatalf("second subscription %v", m)
	}
}

func TestClientIgnoresOtherCameras(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = func(me string) map[string]any {
		body := screenSpeakers(me)
		body["speakers"] = append(body["speakers"].([]map[string]any),
			map[string]any{"session_id": "s-phone2", "user_id": "u-phone2", "name": "p2", "cam_state": true})
		return body
	}
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "subscription", func() bool { return f.count(methodGetScreen) == 1 })
	before := f.count(methodSpeakersState)
	f.joined("s-phone2", true)
	within(t, 5*time.Second, "speakers state asked on a join", func() bool { return f.count(methodSpeakersState) > before })
	time.Sleep(300 * time.Millisecond)
	if f.count(methodGetScreen) != 1 || f.count(methodGetVideo) != 0 {
		t.Fatalf("a camera was subscribed: screen %d video %d", f.count(methodGetScreen), f.count(methodGetVideo))
	}
}

func TestStatsCadence(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.relayMid = ""
	s, _ := newSession(t, f.config(true))
	connect(t, s)

	within(t, 5*time.Second, "pc_ice_stat", func() bool { return f.count(methodPCIceStat) == 1 })
	if f.index(methodPCIceStat) > f.index(methodClientStat) && f.index(methodClientStat) >= 0 {
		t.Error("client_stat before pc_ice_stat")
	}
	within(t, 5*time.Second, "client stats at each tick", func() bool { return f.count(methodClientStat) >= 4 })
	if f.count(methodPCIceStat) != 1 {
		t.Fatalf("%d pc_ice_stat", f.count(methodPCIceStat))
	}
	var rep clientStatReport
	enc := ""
	_ = json.Unmarshal(f.all(methodClientStat)[1].params, &enc)
	if err := zipDecode(enc, &rep); err != nil {
		t.Fatal(err)
	}
	if rep.Audio.In.Mid != 9 || rep.Audio.In.Codec != "opus" || len(rep.Video.OutV2) != 1 ||
		rep.Video.OutV2[0].Mid != 13 || rep.Video.OutV2[0].Codec != "VP8" ||
		rep.Video.OutV2[0].Resolution.Width != 1280 || rep.Video.OutV2[0].Resolution.Height != 720 ||
		rep.Video.OutV2[0].ScalabilityMode != "L1T1" {
		t.Fatalf("report %+v", rep)
	}

	_ = s.Close()
	time.Sleep(statEvery)
	n := s.stats.Load()
	time.Sleep(4 * statEvery)
	if s.stats.Load() != n {
		t.Fatal("stats still counted after Close")
	}
}

func TestStatsNameTheClientsSendMid(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = screenSpeakers
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "client stats", func() bool { return f.count(methodClientStat) >= 2 })
	rs := f.all(methodClientStat)
	var enc string
	_ = json.Unmarshal(rs[len(rs)-1].params, &enc)
	var rep clientStatReport
	if err := zipDecode(enc, &rep); err != nil {
		t.Fatal(err)
	}
	if len(rep.Video.OutV2) != 1 || rep.Video.OutV2[0].Mid != 12 {
		t.Fatalf("send mid %+v", rep.Video.OutV2)
	}
}

func TestKickedRejoinsWithFreshGuest(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(false))
	var refreshed, notified, ended atomic.Int32
	s.SetReconnectCallback(func() { notified.Add(1) })
	s.SetEndedCallback(func(string) { ended.Add(1) })
	cfg := s.cfg
	refresh := cfg.Refresh
	s.cfg.Refresh = func(ctx context.Context) (engine.Credentials, error) {
		refreshed.Add(1)
		return refresh(ctx)
	}
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)

	f.send(methodYouKicked, nil)
	within(t, 20*time.Second, "the rejoin", func() bool { return notified.Load() == 1 })
	if refreshed.Load() != 1 || f.wssCount() != 2 || f.count(methodSubscribe) != 2 || ended.Load() != 0 {
		t.Fatalf("refreshed %d, connect/wss %d, subscribes %d, ended %d",
			refreshed.Load(), f.wssCount(), f.count(methodSubscribe), ended.Load())
	}
	f.mu.Lock()
	second := f.wss[1]
	first := f.wss[0]
	f.mu.Unlock()
	if second.auth != "Bearer tok2" || first.auth != "Bearer tok1" || second.session == first.session {
		t.Fatalf("second join %+v after %+v", second, first)
	}
	within(t, 10*time.Second, "connected after the rejoin", s.CanSend)
}

func TestSocketCloseRejoins(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(false))
	var notified, ended atomic.Int32
	s.SetReconnectCallback(func() { notified.Add(1) })
	s.SetEndedCallback(func(string) { ended.Add(1) })
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)

	f.dropSocket()
	within(t, 20*time.Second, "the rejoin", func() bool { return notified.Load() == 1 })
	if f.wssCount() != 2 || f.count(methodSubscribe) != 2 || ended.Load() != 0 {
		t.Fatalf("connect/wss %d, subscribes %d, ended %d", f.wssCount(), f.count(methodSubscribe), ended.Load())
	}
}

func TestACloseSessionDoesNotRejoin(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)
	_ = s.Close()
	time.Sleep(500 * time.Millisecond)
	if f.wssCount() != 1 {
		t.Fatalf("%d joins after Close", f.wssCount())
	}
	if err := s.Connect(context.Background()); err == nil {
		t.Fatal("a closed session connected")
	}
}

// The reconnector waits 2 s, 4 s, ... between attempts (internal/engine owns
// the pace), so this takes about two minutes; -short skips it.
func TestTenFailedRejoinsEnd(t *testing.T) {
	if testing.Short() {
		t.Skip("the reconnector's own backoff makes this take two minutes")
	}
	t.Parallel()
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(false))
	ended := make(chan string, 2)
	s.SetEndedCallback(func(reason string) { ended <- reason })
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)

	f.mu.Lock()
	f.wssStatus = http.StatusInternalServerError
	f.mu.Unlock()
	f.dropSocket()
	select {
	case <-ended:
	case <-time.After(5 * time.Minute):
		t.Fatal("the session never ended")
	}
	// Only failures count, and the session ends once more than ten have failed.
	if n := f.wssCount(); n != 12 {
		t.Fatalf("%d connect/wss calls, want the first join and eleven failed rejoins", n)
	}
}

func TestAJoinThatNeverGetsYouJoinedFails(t *testing.T) {
	fast(t)
	old := joinWait
	joinWait = 200 * time.Millisecond
	t.Cleanup(func() { joinWait = old })
	f := newFakeDion(t)
	f.wssStatus = 0
	// A socket that never answers the subscribe.
	silent := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		c, err := (&websocket.Upgrader{CheckOrigin: func(*http.Request) bool { return true }}).Upgrade(w, r, nil)
		if err != nil {
			return
		}
		_ = c.WriteJSON(map[string]any{"jsonrpc": "2.0", "method": methodConnected})
		time.Sleep(2 * time.Second)
		_ = c.Close()
	}))
	t.Cleanup(silent.Close)
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]string{"url": "ws" + strings.TrimPrefix(silent.URL, "http")})
	}))
	t.Cleanup(api.Close)
	cfg := f.config(false)
	cfg.Extra["api"] = api.URL
	s, _ := newSession(t, cfg)
	err := s.Connect(context.Background())
	if err == nil || !strings.Contains(err.Error(), "you_joined") {
		t.Fatalf("Connect error = %v", err)
	}
}

func TestConnectWSSRefusalIsAnError(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.wssStatus = http.StatusForbidden
	s, _ := newSession(t, f.config(false))
	if err := s.Connect(context.Background()); err == nil {
		t.Fatal("a refused connect/wss connected")
	}
}

func TestServerRetriesACameraRefusedWithoutParams(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.videoBare = 1
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	f.joined("s-a", true)
	within(t, 5*time.Second, "the subscription tried again", func() bool { return f.count(methodGetVideo) >= 2 })
	rs := f.all(methodGetVideo)
	var first, second map[string]string
	_ = json.Unmarshal(rs[0].params, &first)
	_ = json.Unmarshal(rs[1].params, &second)
	if second["session_id"] != "s-a" || second["transceiver_id"] != first["transceiver_id"] {
		t.Fatalf("retry %v after %v", second, first)
	}
	time.Sleep(4 * screenRetry)
	if f.count(methodGetVideo) != 2 {
		t.Fatalf("%d subscriptions after the confirmed one", f.count(methodGetVideo))
	}
}

func TestClientKeepsAskingWhateverTheAnswer(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = screenSpeakers
	f.screenCodes = []int{-1, 500, 0}
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "three requests", func() bool { return f.count(methodGetScreen) >= 3 })
	rs := f.all(methodGetScreen)
	for i := 1; i < 3; i++ {
		gap := rs[i].at.Sub(rs[i-1].at)
		if gap < screenRetry-10*time.Millisecond || gap > 4*screenRetry {
			t.Errorf("request %d came after %s, want about %s", i, gap, screenRetry)
		}
	}
	time.Sleep(6 * screenRetry)
	if f.count(methodGetScreen) != 3 {
		t.Fatalf("%d requests after the confirmation", f.count(methodGetScreen))
	}
}

func TestServerAsksSpeakersStateUntilAnswered(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	statEvery = time.Hour
	f.speakersSkip = 1
	f.speakers = func(me string) map[string]any {
		return map[string]any{
			"speakers": []map[string]any{
				{"session_id": "s-a", "user_id": "u-s-a", "name": "n-s-a", "cam_state": true},
			},
			"screensharing": map[string]any{"session_id": me},
		}
	}
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "a second speakers state", func() bool { return f.count(methodSpeakersState) >= 2 })
	rs := f.all(methodSpeakersState)
	if gap := rs[1].at.Sub(rs[0].at); gap < screenRetry-10*time.Millisecond {
		t.Errorf("asked again after %s, want about %s", gap, screenRetry)
	}
	within(t, 5*time.Second, "the listed guest subscribed", func() bool { return f.count(methodGetVideo) == 1 })
	n := f.count(methodSpeakersState)
	time.Sleep(6 * screenRetry)
	if f.count(methodSpeakersState) != n {
		t.Fatal("still asking after the answer")
	}
}

func ghostSharer(string) map[string]any {
	return map[string]any{
		"speakers":      []map[string]any{{"session_id": "s-ghost", "user_id": "u-ghost", "name": "g"}},
		"screensharing": map[string]any{"session_id": "s-ghost", "user_id": "u-ghost"},
	}
}

func TestServerSwitchesOnAgainUntilConfirmed(t *testing.T) {
	fast(t)
	statEvery = time.Hour
	f := newFakeDion(t)
	f.speakers = ghostSharer
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "switch_on repeated", func() bool { return f.count(methodScreenOn) >= 3 })
	// The quality change is the frame after its switch_on: wait for it, a read
	// between the two frames is not a missing one.
	within(t, 5*time.Second, "a quality change with each switch_on", func() bool { return f.count(methodScreenQuality) >= 3 })

	// Confirmed: it stops. Then an answer that stops naming it brings it back.
	f.mu.Lock()
	f.speakers = func(me string) map[string]any {
		return map[string]any{"speakers": []any{}, "screensharing": map[string]any{"session_id": me}}
	}
	f.mu.Unlock()
	time.Sleep(3 * screenRetry)
	n := f.count(methodScreenOn)
	time.Sleep(6 * screenRetry)
	if f.count(methodScreenOn) != n {
		t.Fatal("switch_on repeated after the call named this join as the sharer")
	}
	f.mu.Lock()
	f.speakers = ghostSharer
	f.mu.Unlock()
	// Confirmed asks are slow (a stats tick); an answer arrives on the next one.
	statEvery = time.Hour
	s.mu.Lock()
	g := s.gen
	s.mu.Unlock()
	g.try("speakers state", g.sig.speakersState)
	within(t, 5*time.Second, "switch_on again", func() bool { return f.count(methodScreenOn) > n })
}

func TestServerSwitchesOnAgainWhenTheCallRefuses(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.switchErr = 1
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "switch_on retried after the refusal", func() bool { return f.count(methodScreenOn) >= 2 })
}

// While a lost server is still named as the sharer, DION refuses every
// switch_on (104, for up to 15 s). The refusal's retry and the speakers poll's
// own re-send share one pace: never two switch_on within a retry period.
func TestServerSwitchOnKeepsOnePaceWhileRefused(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.switchErr = 1 << 20
	f.speakers = ghostSharer
	s, _ := newSession(t, f.config(true))
	connect(t, s)
	within(t, 5*time.Second, "the first switch_on", func() bool { return f.count(methodScreenOn) > 0 })
	window := 20 * screenRetry
	time.Sleep(window)
	rs := f.all(methodScreenOn)
	if limit := int(window/screenRetry) + 2; len(rs) > limit {
		t.Fatalf("%d switch_on in %s, want at most %d (one a retry period)", len(rs), window, limit)
	}
	for i := 1; i < len(rs); i++ {
		if gap := rs[i].at.Sub(rs[i-1].at); gap < screenRetry-10*time.Millisecond {
			t.Fatalf("switch_on %d of %d came %s after the one before, want at least %s", i, len(rs), gap, screenRetry)
		}
	}
	if len(rs) < 5 {
		t.Fatalf("only %d switch_on in %s: the refusals stopped the asking", len(rs), window)
	}
}

func TestSwitchOnRefusalDecodes(t *testing.T) {
	ev := decodeFrame(frame{Method: dionSwitchOnAnswer, Error: &rpcError{Code: 104}})
	if r, ok := ev.(screenSwitchResult); !ok || r.Code != 104 {
		t.Fatalf("%+v", ev)
	}
	if r, ok := decodeFrame(frame{Method: dionSwitchOnAnswer}).(screenSwitchResult); !ok || r.Code != 0 {
		t.Fatal("an answer without error must decode as ok")
	}
}

func TestServerLeavesBeforeARejoin(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(true))
	var notified atomic.Int32
	s.SetReconnectCallback(func() { notified.Add(1) })
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)

	s.Reconnect("test")
	within(t, 20*time.Second, "the rejoin", func() bool { return notified.Load() == 1 })
	if f.count(methodScreenOff) != 1 {
		t.Fatalf("%d screensharing_switch_off", f.count(methodScreenOff))
	}
	if f.index(methodScreenOff) > f.index(methodSubscribe)+0 && f.count(methodSubscribe) < 2 {
		t.Fatal("order")
	}
	within(t, 5*time.Second, "a normal close frame", func() bool {
		f.mu.Lock()
		defer f.mu.Unlock()
		return len(f.closeCodes) >= 1 && f.closeCodes[0] == websocket.CloseNormalClosure
	})
}

func TestNoSwitchOffWhenTheCallEndedTheJoin(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	s, _ := newSession(t, f.config(true))
	var notified atomic.Int32
	s.SetReconnectCallback(func() { notified.Add(1) })
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)
	f.send(methodYouKicked, nil)
	within(t, 20*time.Second, "the rejoin", func() bool { return notified.Load() == 1 })
	if f.count(methodScreenOff) != 0 {
		t.Fatal("switch_off sent after the call ended the join")
	}
}

func TestPastSessionsAreNothing(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	f.speakers = func(string) map[string]any { return map[string]any{"speakers": []any{}} }
	s, _ := newSession(t, f.config(true))
	var notified atomic.Int32
	s.SetReconnectCallback(func() { notified.Add(1) })
	connect(t, s)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go s.WatchConnection(ctx)
	f.mu.Lock()
	old := f.wss[0].session
	f.mu.Unlock()
	s.Reconnect("test")
	within(t, 20*time.Second, "the rejoin", func() bool { return notified.Load() == 1 })
	f.joined(old, true)
	f.joined("s-real", true)
	within(t, 5*time.Second, "the real guest subscribed", func() bool { return f.count(methodGetVideo) >= 1 })
	time.Sleep(200 * time.Millisecond)
	for _, r := range f.all(methodGetVideo) {
		var m map[string]string
		_ = json.Unmarshal(r.params, &m)
		if m["session_id"] == old {
			t.Fatal("the server subscribed the camera of its own past session")
		}
	}
}

func TestClientIgnoresItsOwnPastSessions(t *testing.T) {
	fast(t)
	f := newFakeDion(t)
	var mu sync.Mutex
	var old string
	f.speakers = func(string) map[string]any {
		mu.Lock()
		defer mu.Unlock()
		return map[string]any{"speakers": []any{}, "screensharing": map[string]any{"session_id": old, "user_id": "u"}}
	}
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	mu.Lock()
	old = f.wss[0].session
	mu.Unlock()
	// a rejoined client: the old id is a past one now
	s.mu.Lock()
	s.past[old] = true
	s.mu.Unlock()
	f.send(methodSpeakerJoin, map[string]any{"session_id": "s-x", "user_id": "u", "name": "n"})
	time.Sleep(300 * time.Millisecond)
	if f.count(methodGetScreen) != 0 {
		t.Fatal("the client subscribed to its own session")
	}
}

func sharerSpeakers(id string) func(string) map[string]any {
	return func(string) map[string]any {
		return map[string]any{
			"speakers":      []map[string]any{{"session_id": id, "user_id": "u-" + id, "name": "srv"}},
			"screensharing": map[string]any{"session_id": id, "user_id": "u-" + id},
		}
	}
}

func TestClientDropsASharerThatSendsNothing(t *testing.T) {
	fast(t)
	old := stallAfter
	stallAfter = 300 * time.Millisecond
	t.Cleanup(func() { stallAfter = old })
	f := newFakeDion(t)
	f.speakers = sharerSpeakers("s-ghost")
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "subscription", func() bool { return f.count(methodGetScreen) == 1 })
	within(t, 5*time.Second, "the ghost dropped", func() bool {
		_, sh, ok := peekGen(s)
		return sh == "" && !ok
	})
	// The ghost is still named: that counts as nobody, no new subscription.
	time.Sleep(6 * screenRetry)
	if f.count(methodGetScreen) != 1 {
		t.Fatalf("%d subscriptions to a stale sharer", f.count(methodGetScreen))
	}
	// A new server takes over.
	f.mu.Lock()
	f.speakers = sharerSpeakers("s-new")
	f.mu.Unlock()
	within(t, 5*time.Second, "the new sharer", func() bool { return f.count(methodGetScreen) == 2 })
	var m map[string]string
	_ = json.Unmarshal(f.all(methodGetScreen)[1].params, &m)
	if m["session_id"] != "s-new" || m["transceiver_id"] != "14" {
		t.Fatalf("second subscription %v", m)
	}
}

func TestClientKeepsASharerWhoseVideoArrives(t *testing.T) {
	fast(t)
	old := stallAfter
	stallAfter = 300 * time.Millisecond
	t.Cleanup(func() { stallAfter = old })
	f := newFakeDion(t)
	f.relayMid = "14"
	f.speakers = sharerSpeakers("s-live")
	s, _ := newSession(t, f.config(false))
	connect(t, s)
	within(t, 5*time.Second, "subscription", func() bool { return f.count(methodGetScreen) == 1 })
	stop := make(chan struct{})
	defer close(stop)
	var seq atomic.Uint32
	go func() {
		for {
			select {
			case <-stop:
				return
			case <-time.After(20 * time.Millisecond):
				n := seq.Add(1)
				_ = f.relay.WriteRTP(&rtp.Packet{
					Header:  rtp.Header{Version: 2, PayloadType: 96, SequenceNumber: uint16(n), Timestamp: n * 1800}, //nolint:gosec // wraps
					Payload: []byte{0x10, 0x02, 0x00, 0x9d, 0x01, 0x2a, 0x40, 0x01},
				})
			}
		}
	}()
	time.Sleep(2 * time.Second)
	if _, sh, ok := peekGen(s); sh != "s-live" || !ok {
		t.Fatalf("the sharer was dropped while its video arrived: %q %v", sh, ok)
	}
}

func peekGen(s *Session) (string, string, bool) {
	s.mu.Lock()
	g := s.gen
	s.mu.Unlock()
	if g == nil {
		return "", "", false
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	return g.sessionID, g.sharer.sessionID, g.screenOK
}
