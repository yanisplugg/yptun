// Portions adapted from kulikov0/whitelist-bypass (MIT), relay/dion.

package dion

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/gorilla/websocket"

	authdion "github.com/openlibrecommunity/olcrtc/internal/auth/dion"
	"github.com/openlibrecommunity/olcrtc/internal/logger"
	"github.com/openlibrecommunity/olcrtc/internal/protect"
)

// Signalling errors.
var (
	ErrSignalClosed    = errors.New("dion: signalling socket closed")
	ErrNotConnected    = errors.New("dion: first frame was not the connected notice")
	ErrConnectedNotice = errors.New("dion: no connected notice")
)

// Server and client methods, as the web client speaks them.
const (
	methodConnected   = "server:notify:main:connected"
	methodYouJoined   = "server:you_joined"
	methodSDPAnswer   = "server:sdp_answer"
	methodSpeakerJoin = "server:speaker_joined"
	methodSpeakerLeft = "server:speaker_disconnected"
	methodSpeakersRsp = "server:response:conf_speakers_state_zip"
	methodVideoRsp    = "server:response:get_video_from_user"
	methodScreenRsp   = "server:response:get_screensharing_from_user"
	methodYouKicked   = "server:you_kicked"

	methodSubscribe     = "client:main:request:subscribe:conference"
	methodSDPOffer      = "client:request:media:sdp_offer"
	methodCandidates    = "client:request:send_ice_candidates_zip"
	methodPCIceStat     = "client:request:pc_ice_stat"
	methodClientStat    = "client:request:client_stat_zip"
	methodSpeakersState = "client:request:conf_speakers_state_zip"
	methodGetVideo      = "client:request:get_video_from_user"
	methodGetScreen     = "client:request:get_screensharing_from_user"
	methodCamState      = "client:request:cam_state_change"
	methodScreenOn      = "client:request:screensharing_switch_on"
	methodScreenQuality = "client:request:screensharing_quality_change"
	methodScreenOff     = "client:request:screensharing_switch_off"
	methodScreenOnRsp   = "server:response:your_screensharing_switch_on"

	productVersion      = "6.14.0"
	subscriptionVersion = "2.0"
	// jsonRPCVersion is the "jsonrpc" member of every frame: the JSON-RPC 2.0 version,
	// not the subscription version above.
	jsonRPCVersion = "2.0"

	// Keys of the request params.
	keySessionID     = "session_id"
	keyEventID       = "event_id"
	keyMethod        = "method"
	keyParams        = "params"
	keyUserID        = "user_id"
	keyUsername      = "username"
	keyJSONRPC       = "jsonrpc"
	keyTransceiverID = "transceiver_id"

	readIdle       = 60 * time.Second
	eventsBuffer   = 64
	handshakeWait  = 10 * time.Second
	writeWait      = 10 * time.Second
	closeFrameWait = 300 * time.Millisecond
)

// connectedWait is how long dialSignal waits for the connected notice; a test seam.
//
//nolint:gochecknoglobals // test seam
var connectedWait = 15 * time.Second

type frame struct {
	JSONRPC string          `json:"jsonrpc"`
	Method  string          `json:"method,omitempty"`
	Params  json.RawMessage `json:"params,omitempty"`
	Error   *rpcError       `json:"error,omitempty"`
}

type rpcError struct {
	Code    int    `json:"code"`
	Message string `json:"message"`
}

type transceiverDesc struct {
	TransceiverID string `json:"transceiver_id"`
	SessionID     string `json:"session_id"`
	Direction     string `json:"direction"`
	Ctype         string `json:"ctype"`
}

type dataChannelDesc struct {
	ID    int    `json:"id"`
	Label string `json:"label"`
}

type sdpOfferParams struct {
	MicState              bool              `json:"mic_state"`
	CamState              bool              `json:"cam_state"`
	NoiseSuppressionState bool              `json:"noise_suppression_state"`
	VideoQuality          *string           `json:"video_quality"`
	ScreenSharingQuality  string            `json:"screen_sharing_quality"`
	Datachannels          []dataChannelDesc `json:"datachannels"`
	Transceivers          []transceiverDesc `json:"transceivers"`
	Offer                 string            `json:"offer"`
}

type sdpAnswerParams struct {
	Answer string `json:"answer"`
}

type sdpEnvelope struct {
	Type string `json:"type"`
	SDP  string `json:"sdp"`
}

// iceCandidate is the browser's RTCIceCandidateInit.
//
//nolint:tagliatelle // the browser's camelCase wire names
type iceCandidate struct {
	Candidate        string  `json:"candidate"`
	SDPMid           *string `json:"sdpMid"`
	SDPMLineIndex    *uint16 `json:"sdpMLineIndex"`
	UsernameFragment string  `json:"usernameFragment,omitempty"`
}

type iceServer struct {
	URLs       []string `json:"urls"`
	Username   string   `json:"username"`
	Credential string   `json:"credential"`
}

type youJoinedParams struct {
	IceServers []iceServer `json:"ice_servers"`
}

// Events delivered by (*signal).events.
type (
	sigEvent interface{ sigEvent() }

	youJoined struct{ ICE []iceServer }
	sdpAnswer struct{ SDP string }

	speakerJoined struct {
		SessionID, UserID, Name string
		Cam                     bool
	}
	speakerLeft struct{ SessionID string }

	speaker struct {
		SessionID string `json:"session_id"`
		UserID    string `json:"user_id"`
		Name      string `json:"name"`
		Cam       bool   `json:"cam_state"`
		IsGuest   bool   `json:"is_guest"`
	}
	speakers struct {
		List   []speaker
		Sharer *speaker
	}

	subscribeResult struct {
		RPC, SessionID, Mid string
		Code                int
		Msg                 string
	}
	// screenSwitchResult is the call's answer to screensharing_switch_on;
	// an error means another session may hold the share.
	screenSwitchResult struct{ Code int }
	kicked             struct{}
	closed             struct{ err error }
)

func (youJoined) sigEvent()          {}
func (sdpAnswer) sigEvent()          {}
func (speakerJoined) sigEvent()      {}
func (speakerLeft) sigEvent()        {}
func (speakers) sigEvent()           {}
func (subscribeResult) sigEvent()    {}
func (kicked) sigEvent()             {}
func (screenSwitchResult) sigEvent() {}
func (closed) sigEvent()             {}

// signal is one DION signalling socket.
type signal struct {
	conn    *websocket.Conn
	writeMu sync.Mutex
	shut    atomic.Bool
	done    chan struct{}
	out     chan sigEvent
	// self is this join's session id (a string), for the trace.
	self atomic.Value
}

// dialSignal opens the socket with the web client's identity and waits for the
// connected notice. A nil dialer gets the protected default.
func dialSignal(ctx context.Context, wssURL string, d *websocket.Dialer) (*signal, error) {
	if !strings.Contains(wssURL, "socket_version=") {
		sep := "&"
		if !strings.Contains(wssURL, "?") {
			sep = "?"
		}
		wssURL += sep + "socket_version=2.0"
	}
	if d == nil {
		nd := protect.NewWebSocketDialer(handshakeWait)
		d = &nd
	}
	header := http.Header{}
	authdion.Headers(header)
	conn, resp, err := d.DialContext(ctx, wssURL, header)
	if resp != nil && resp.Body != nil {
		_ = resp.Body.Close()
	}
	if err != nil {
		return nil, fmt.Errorf("dion: signalling dial: %w", err)
	}
	_ = conn.SetReadDeadline(time.Now().Add(connectedWait))
	var f frame
	if err := conn.ReadJSON(&f); err != nil {
		_ = conn.Close()
		return nil, fmt.Errorf("%w: %w", ErrConnectedNotice, err)
	}
	if logger.IsVerbose() {
		logger.Debugf("%s", traceIn(f, nil, ""))
	}
	if f.Method != methodConnected {
		_ = conn.Close()
		return nil, fmt.Errorf("%w: %s", ErrNotConnected, f.Method)
	}
	s := &signal{conn: conn, done: make(chan struct{}), out: make(chan sigEvent, eventsBuffer)}
	go s.readLoop()
	return s, nil
}

func (s *signal) events() <-chan sigEvent { return s.out }

// setSelf names this join's session, so the trace can tell it in a speakers answer.
func (s *signal) setSelf(id string) { s.self.Store(id) }

func (s *signal) selfID() string {
	id, _ := s.self.Load().(string)
	return id
}

func (s *signal) close() error {
	if !s.shut.CompareAndSwap(false, true) {
		return nil
	}
	close(s.done)
	// A close frame first, so the call drops the session at once; bounded, and
	// closing the conn right after unblocks a write stalled under writeMu.
	_ = s.conn.WriteControl(websocket.CloseMessage,
		websocket.FormatCloseMessage(websocket.CloseNormalClosure, ""), time.Now().Add(closeFrameWait))
	if err := s.conn.Close(); err != nil {
		return fmt.Errorf("dion: signalling close: %w", err)
	}
	return nil
}

// emit hands an event to the reader's consumer, giving up once the socket is closed locally.
func (s *signal) emit(ev sigEvent) {
	select {
	case s.out <- ev:
	case <-s.done:
	}
}

func (s *signal) readLoop() {
	defer close(s.out)
	var end error
	for {
		_ = s.conn.SetReadDeadline(time.Now().Add(readIdle))
		_, raw, err := s.conn.ReadMessage()
		if err != nil {
			end = err
			break
		}
		var f frame
		if json.Unmarshal(raw, &f) != nil {
			continue
		}
		ev := decodeFrame(f)
		if logger.IsVerbose() {
			logger.Debugf("%s", traceIn(f, ev, s.selfID()))
		}
		if ev != nil {
			s.emit(ev)
		}
	}
	if s.shut.Load() {
		end = nil
	}
	// The one closed event: best effort once the consumer is gone.
	select {
	case s.out <- closed{err: end}:
	default:
		s.emit(closed{err: end})
	}
}

func decodeFrame(f frame) sigEvent {
	switch f.Method {
	case methodYouJoined:
		var p youJoinedParams
		if json.Unmarshal(f.Params, &p) != nil {
			return nil
		}
		return youJoined{ICE: p.IceServers}
	case methodSDPAnswer:
		var p sdpAnswerParams
		var env sdpEnvelope
		if json.Unmarshal(f.Params, &p) != nil || zipDecode(p.Answer, &env) != nil {
			return nil
		}
		return sdpAnswer{SDP: env.SDP}
	case methodSpeakerJoin:
		var p struct {
			SessionID string `json:"session_id"`
			UserID    string `json:"user_id"`
			Name      string `json:"name"`
			CamState  bool   `json:"cam_state"`
		}
		if json.Unmarshal(f.Params, &p) != nil {
			return nil
		}
		return speakerJoined{SessionID: p.SessionID, UserID: p.UserID, Name: p.Name, Cam: p.CamState}
	case methodSpeakerLeft:
		var p struct {
			SessionID string `json:"session_id"`
		}
		if json.Unmarshal(f.Params, &p) != nil {
			return nil
		}
		return speakerLeft{SessionID: p.SessionID}
	case methodSpeakersRsp:
		return decodeSpeakers(f.Params)
	case methodVideoRsp, methodScreenRsp:
		var p struct {
			SessionID     string `json:"session_id"`
			TransceiverID string `json:"transceiver_id"`
		}
		_ = json.Unmarshal(f.Params, &p)
		r := subscribeResult{RPC: f.Method, SessionID: p.SessionID, Mid: p.TransceiverID}
		if f.Error != nil {
			r.Code, r.Msg = f.Error.Code, f.Error.Message
		}
		return r
	case methodScreenOnRsp:
		return decodeSwitch(f)
	case methodYouKicked:
		return kicked{}
	}
	return nil
}

func decodeSwitch(f frame) sigEvent {
	r := screenSwitchResult{}
	if f.Error != nil {
		r.Code = f.Error.Code
	}
	return r
}

func decodeSpeakers(params json.RawMessage) sigEvent {
	var enc string
	if json.Unmarshal(params, &enc) != nil {
		return nil
	}
	var body struct {
		Speakers      []speaker `json:"speakers"`
		Screensharing *speaker  `json:"screensharing"`
	}
	if zipDecode(enc, &body) != nil {
		return nil
	}
	ev := speakers{List: body.Speakers}
	if body.Screensharing != nil && body.Screensharing.SessionID != "" {
		ev.Sharer = body.Screensharing
	}
	return ev
}

func (s *signal) send(method string, params any) error {
	raw, err := json.Marshal(map[string]any{
		keyJSONRPC: jsonRPCVersion, keyMethod: method, keyParams: params,
	})
	if err != nil {
		return fmt.Errorf("dion: marshal %s: %w", method, err)
	}
	s.writeMu.Lock()
	defer s.writeMu.Unlock()
	if s.shut.Load() {
		return ErrSignalClosed
	}
	_ = s.conn.SetWriteDeadline(time.Now().Add(writeWait))
	if err := s.conn.WriteMessage(websocket.TextMessage, raw); err != nil {
		return fmt.Errorf("dion: write %s: %w", method, err)
	}
	if logger.IsVerbose() {
		logger.Debugf("%s", traceOut(method, raw))
	}
	return nil
}

func (s *signal) sendZip(method string, v any) error {
	enc, err := zipEncode(v)
	if err != nil {
		return err
	}
	return s.send(method, enc)
}

func (s *signal) subscribe(eventID, sessionID string) error {
	return s.send(methodSubscribe, map[string]any{
		keyEventID:             eventID,
		"conf_user_session_id": sessionID,
		"main_user_session_id": nil,
		"product_version":      productVersion,
		"subscription_version": subscriptionVersion,
	})
}

func (s *signal) sendOffer(envelope string, transceivers []transceiverDesc, channels []dataChannelDesc) error {
	return s.send(methodSDPOffer, sdpOfferParams{
		NoiseSuppressionState: true,
		ScreenSharingQuality:  "default",
		Datachannels:          channels,
		Transceivers:          transceivers,
		Offer:                 envelope,
	})
}

func (s *signal) sendCandidates(cands []iceCandidate) error {
	enc := make([]string, 0, len(cands))
	for _, c := range cands {
		raw, err := json.Marshal(c)
		if err != nil {
			return fmt.Errorf("dion: encode candidate: %w", err)
		}
		enc = append(enc, base64.StdEncoding.EncodeToString(raw))
	}
	return s.sendZip(methodCandidates, map[string]any{"candidates": enc})
}

func (s *signal) screenShareOn() error { return s.send(methodScreenOn, map[string]any{}) }

func (s *signal) screenShareOff() error { return s.send(methodScreenOff, map[string]any{}) }

func (s *signal) screenShareQuality(q string) error {
	return s.send(methodScreenQuality, map[string]any{"quality": q})
}

func (s *signal) camOn() error { return s.send(methodCamState, map[string]any{"state": true}) }

func (s *signal) getVideoFrom(sessionID, userID, name, mid string) error {
	return s.send(methodGetVideo, map[string]any{
		keySessionID: sessionID, keyTransceiverID: mid, keyUserID: userID, keyUsername: name,
	})
}

func (s *signal) getScreenShareFrom(sessionID, userID, mid string) error {
	return s.send(methodGetScreen, map[string]any{
		keySessionID: sessionID, keyTransceiverID: mid, keyUserID: userID,
	})
}

func (s *signal) speakersState() error {
	return s.sendZip(methodSpeakersState, map[string]any{
		"session_ids": []string{},
		"tile_params": map[string]any{
			"mode":            "mosaic",
			"mosaic_params":   map[string]any{"max_tiles_count": 9},
			"is_mode_blocked": false,
		},
		"input_video_quality": "auto",
		"screen_params":       map[string]any{"height": 720, "width": 1280},
	})
}

func (s *signal) pcIceStat() error { return s.send(methodPCIceStat, map[string]any{"device": "web"}) }

func (s *signal) clientStat(r clientStatReport) error { return s.sendZip(methodClientStat, r) }

type clientStatResolution struct {
	Height int `json:"height"`
	Width  int `json:"width"`
}

type clientStatRemote struct {
	Jitter              float64 `json:"jitter"`
	FractionPacketsLost float64 `json:"fraction_packets_lost"`
	PacketsLost         int     `json:"packets_lost"`
	RTT                 float64 `json:"rtt"`
}

type clientStatVideoIn struct {
	BytesReceived            int64                `json:"bytes_received"`
	Codec                    string               `json:"codec"`
	IsEnabled                bool                 `json:"is_enabled"`
	JitterBufferDelay        float64              `json:"jitter_buffer_delay"`
	JitterBufferEmittedCount int                  `json:"jitter_buffer_emitted_count"`
	Jitter                   float64              `json:"jitter"`
	Mid                      int                  `json:"mid"`
	PacketsLost              int                  `json:"packets_lost"`
	PacketsReceived          int                  `json:"packets_received"`
	Framerate                int                  `json:"framerate"`
	FreezeCount              int                  `json:"freeze_count"`
	Resolution               clientStatResolution `json:"resolution"`
	Rid                      string               `json:"rid"`
	TotalFreezesDuration     int                  `json:"total_freezes_duration"`
	SessionID                string               `json:"session_id"`
}

type clientStatVideoOut struct {
	Mid                  int                  `json:"mid"`
	BytesSent            int64                `json:"bytes_sent"`
	Codec                string               `json:"codec"`
	IsEnabled            bool                 `json:"is_enabled"`
	PacketsSent          int                  `json:"packets_sent"`
	RemoteStats          clientStatRemote     `json:"remote_stats"`
	TargetBitrate        int                  `json:"target_bitrate"`
	Framerate            int                  `json:"framerate"`
	FreezeCount          int                  `json:"freeze_count"`
	Resolution           clientStatResolution `json:"resolution"`
	Rid                  string               `json:"rid"`
	TotalFreezesDuration int                  `json:"total_freezes_duration"`
	SessionID            string               `json:"session_id"`
	ScalabilityMode      string               `json:"scalability_mode"`
}

type clientStatAudioIn struct {
	BytesReceived            int64   `json:"bytes_received"`
	Codec                    string  `json:"codec"`
	IsEnabled                bool    `json:"is_enabled"`
	JitterBufferDelay        float64 `json:"jitter_buffer_delay"`
	JitterBufferEmittedCount int     `json:"jitter_buffer_emitted_count"`
	Jitter                   float64 `json:"jitter"`
	Mid                      int     `json:"mid"`
	PacketsLost              int     `json:"packets_lost"`
	PacketsReceived          int     `json:"packets_received"`
}

type clientStatConnection struct {
	BytesReceived int64   `json:"bytes_received"`
	BytesSent     int64   `json:"bytes_sent"`
	CurrentRTT    float64 `json:"current_rtt"`
}

type clientStatReport struct {
	ReportTimeUnixMS int64                `json:"report_time_unix_ms"`
	Connection       clientStatConnection `json:"connection"`
	Audio            struct {
		In clientStatAudioIn `json:"in"`
	} `json:"audio"`
	Video struct {
		In    []clientStatVideoIn  `json:"in"`
		OutV2 []clientStatVideoOut `json:"out_v2"`
		Out   clientStatVideoOut   `json:"out"`
	} `json:"video"`
	Screensharing struct{} `json:"screensharing"`
}
