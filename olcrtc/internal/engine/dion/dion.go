// Portions adapted from kulikov0/whitelist-bypass (MIT), relay/dion.

// Package dion is the engine for DION video meetings (dion.vc): both ends join
// a call as guests, negotiate the web client's fixed 17-line offer over the
// call's WebSocket signalling, and carry the vp8channel VP8 track - the server
// publishing it as a screen share, the client as a camera.
//
// DION ends a call for everybody about every 90 minutes (server:you_kicked);
// the engine rejoins as a fresh guest at once.
package dion

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"sync"
	"sync/atomic"
	"time"

	"github.com/google/uuid"
	"github.com/pion/interceptor"
	"github.com/pion/rtcp"
	"github.com/pion/webrtc/v4"

	authdion "github.com/openlibrecommunity/olcrtc/internal/auth/dion"
	"github.com/openlibrecommunity/olcrtc/internal/engine"
	"github.com/openlibrecommunity/olcrtc/internal/logger"
	"github.com/openlibrecommunity/olcrtc/internal/protect"
)

// Session errors.
var (
	ErrSessionClosed   = errors.New("dion: session closed")
	ErrNoVideoTrack    = errors.New("dion: nothing to publish: the engine carries a video transport only")
	ErrSendUnsupported = errors.New("dion: send requires the video transport")
	ErrConnectFailed   = errors.New("dion: peer connection failed")
	ErrConnectTimeout  = errors.New("dion: peer connection did not connect")
	ErrNoYouJoined     = errors.New("dion: no you_joined from the call")
	ErrNoAnswer        = errors.New("dion: no sdp_answer from the call")
	ErrWSSRefused      = errors.New("dion: connect/wss refused")
	ErrNoSignalURL     = errors.New("dion: connect/wss gave no url")
	ErrLayoutDrift     = errors.New("dion: offer layout drifted")
	ErrNoSender        = errors.New("dion: no sender on the send line")
	ErrNoEventID       = errors.New("dion: no event_id in the credentials")
)

const (
	maxReconnects = 10
	defaultAPI    = "https://api.dion.vc"
	wssPath       = "/conference/v1/connect/wss"
	errorLimit    = 512
	// leaveWait bounds how long a rejoin waits for the call to hear screensharing_switch_off.
	leaveWait = time.Second
	bodyLimit = 1 << 20

	videoPayloadType = 96
	audioPayloadType = 111
)

// Waits and cadences, package variables so tests can shorten them.
//
//nolint:gochecknoglobals // test seams
var (
	joinWait         = 15 * time.Second
	answerWait       = 20 * time.Second
	iceWait          = 30 * time.Second
	speakersAfterICE = 500 * time.Millisecond
	statFirst        = 1500 * time.Millisecond
	statEvery        = 10 * time.Second
	screenRetry      = 2 * time.Second
	stallAfter       = 4 * time.Second
	staleExpiry      = 60 * time.Second
)

var (
	_ engine.Session               = (*Session)(nil)
	_ engine.VideoTrackCapable     = (*Session)(nil)
	_ engine.KeyframeRequestSource = (*Session)(nil)
	_ engine.VideoCodecSelector    = (*Session)(nil)
)

// Session is an engine.Session over one DION call.
type Session struct {
	cfg engine.Config

	mu sync.Mutex
	// What the provider issued: the guest's token and the call it joins.
	token, eventID, api string
	gen                 *generation
	// past is every session id this Session has joined as, in any generation.
	past map[string]bool

	video    engine.VideoTrackState
	keyframe atomic.Pointer[func()]
	// stats counts the client_stat reports sent, for tests.
	stats atomic.Int64

	engine.Reconnector

	closed       atomic.Bool
	reconnecting atomic.Bool
	closeCh      chan struct{}
	closeOnce    sync.Once
	endOnce      sync.Once
}

// New builds a session from provider credentials: Token is the guest's access
// token, Extra the call's event id and the API base.
func New(_ context.Context, cfg engine.Config) (engine.Session, error) {
	if cfg.Extra[keyEventID] == "" {
		return nil, ErrNoEventID
	}
	s := &Session{cfg: cfg, closeCh: make(chan struct{}), past: map[string]bool{}}
	s.adopt(engine.Credentials{URL: cfg.URL, Token: cfg.Token, Extra: cfg.Extra})
	s.Configure(engine.ReconnectorConfig{
		MaxAttempts: maxReconnects,
		// Only failed attempts count: a call DION ends every 90 minutes is
		// rejoined for as long as the engine runs.
		CountFailures: true,
		Reconnect:     s.reconnect,
		OnError:       func(err error) { logger.Debugf("dion: reconnect failed: %v", err) },
		OnLimit:       func(string) { s.signalEnded("reconnect limit reached") },
		LimitReason:   "reconnect limit reached",
	})
	return s, nil
}

func (s *Session) adopt(creds engine.Credentials) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.token, s.eventID, s.api = creds.Token, creds.Extra[keyEventID], creds.Extra["api"]
	if s.api == "" {
		s.api = defaultAPI
	}
}

// VideoCodec implements engine.VideoCodecSelector.
func (s *Session) VideoCodec() string { return webrtc.MimeTypeVP8 }

// SetKeyframeRequestHandler implements engine.KeyframeRequestSource.
func (s *Session) SetKeyframeRequestHandler(cb func()) {
	if cb == nil {
		s.keyframe.Store(nil)
		return
	}
	s.keyframe.Store(&cb)
}

// AddVideoTrack records the local track the next join publishes.
func (s *Session) AddVideoTrack(track webrtc.TrackLocal) error {
	s.video.StoreVideoTrack(track)
	return nil
}

// SetVideoTrackHandler registers the callback the received video arrives on.
func (s *Session) SetVideoTrackHandler(cb func(*webrtc.TrackRemote, *webrtc.RTPReceiver)) {
	s.video.SetVideoTrackHandler(cb)
}

func (s *Session) resolver() protect.Lookup {
	if s.cfg.Resolver != nil {
		return s.cfg.Resolver
	}
	return protect.NewResolver(s.cfg.DNSServer)
}

// connectWSS asks the API for the call's signalling URL.
func (s *Session) connectWSS(ctx context.Context, client *http.Client, api, token, sessionID string) (string, error) {
	raw, err := json.Marshal(struct {
		SessionID string `json:"session_id"`
	}{sessionID})
	if err != nil {
		return "", fmt.Errorf("dion: encode connect/wss: %w", err)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, api+wssPath, bytes.NewReader(raw))
	if err != nil {
		return "", fmt.Errorf("dion: build connect/wss: %w", err)
	}
	authdion.Headers(req.Header)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := client.Do(req)
	if err != nil {
		return "", fmt.Errorf("dion: connect/wss: %w", err)
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		return "", fmt.Errorf("dion: connect/wss: %w", protect.StatusError(ErrWSSRefused, resp, errorLimit))
	}
	var out struct {
		URL string `json:"url"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, bodyLimit)).Decode(&out); err != nil {
		return "", fmt.Errorf("dion: decode connect/wss: %w", err)
	}
	if out.URL == "" {
		return "", ErrNoSignalURL
	}
	return out.URL, nil
}

// newAPI is pion set up as the web client's media side: VP8 and opus with the
// feedback a browser offers and the default interceptors.
func (s *Session) newAPI(rx *rxClock) (*webrtc.API, error) {
	media := &webrtc.MediaEngine{}
	feedback := []webrtc.RTCPFeedback{
		{Type: "goog-remb"}, {Type: "ccm", Parameter: "fir"}, {Type: "nack"},
		{Type: "nack", Parameter: "pli"}, {Type: "transport-cc"},
	}
	for _, c := range []struct {
		params webrtc.RTPCodecParameters
		kind   webrtc.RTPCodecType
	}{
		{webrtc.RTPCodecParameters{
			RTPCodecCapability: webrtc.RTPCodecCapability{
				MimeType: webrtc.MimeTypeOpus, ClockRate: 48000, Channels: 2, SDPFmtpLine: "minptime=10;useinbandfec=1",
			},
			PayloadType: audioPayloadType,
		}, webrtc.RTPCodecTypeAudio},
		{webrtc.RTPCodecParameters{
			RTPCodecCapability: webrtc.RTPCodecCapability{
				MimeType: webrtc.MimeTypeVP8, ClockRate: 90000, RTCPFeedback: feedback,
			},
			PayloadType: videoPayloadType,
		}, webrtc.RTPCodecTypeVideo},
	} {
		if err := media.RegisterCodec(c.params, c.kind); err != nil {
			return nil, fmt.Errorf("dion: register codec: %w", err)
		}
	}
	settings := webrtc.SettingEngine{}
	apply, err := engine.NewPionSettings(s.cfg.Pion().Options(engine.PionSettingsOptions{
		Resolver:         s.cfg.Resolver,
		LoggerFactory:    logger.NewPionLoggerFactory(),
		IPv4Only:         true,
		DisableMulticast: true,
	}))
	if err != nil {
		return nil, err //nolint:wrapcheck // the shared builder already adds context
	}
	if apply != nil {
		apply(&settings)
	}
	registry := &interceptor.Registry{}
	if err := webrtc.RegisterDefaultInterceptorsWithOptions(
		media, registry, engine.DefaultInterceptorOptions()...,
	); err != nil {
		return nil, fmt.Errorf("dion: interceptors: %w", err)
	}
	registry.Add(rxFactory{rx})
	return webrtc.NewAPI(
		webrtc.WithMediaEngine(media),
		webrtc.WithSettingEngine(settings),
		webrtc.WithInterceptorRegistry(registry),
	), nil
}

// Connect joins the call: connect/wss, the signalling socket, subscribe,
// you_joined, the offer and answer, trickled candidates, and the wait for ICE.
func (s *Session) Connect(ctx context.Context) error {
	if s.closed.Load() {
		return ErrSessionClosed
	}
	if !s.video.HasVideoTracks() {
		return ErrNoVideoTrack
	}
	s.mu.Lock()
	token, eventID, api := s.token, s.eventID, s.api
	s.mu.Unlock()

	resolver := s.resolver()
	client := protect.NewHTTPClient(resolver)
	defer client.CloseIdleConnections()
	sessionID := uuid.NewString()
	s.mu.Lock()
	s.past[sessionID] = true
	s.mu.Unlock()
	wssURL, err := s.connectWSS(ctx, client, api, token, sessionID)
	if err != nil {
		return err
	}
	dialer := protect.NewWebSocketDialer(handshakeWait, resolver)
	sig, err := dialSignal(ctx, wssURL, &dialer)
	if err != nil {
		return err
	}
	gen := newGeneration(s, sig, sessionID)
	s.mu.Lock()
	if s.closed.Load() {
		s.mu.Unlock()
		gen.teardown()
		return ErrSessionClosed
	}
	s.gen = gen
	s.mu.Unlock()
	go gen.run()

	if err := gen.join(ctx, eventID); err != nil {
		gen.teardown()
		s.mu.Lock()
		if s.gen == gen {
			s.gen = nil
		}
		s.mu.Unlock()
		return err
	}
	return nil
}

// readRTCP reads what the call says about the published track until the
// sender closes, and passes its keyframe requests on.
func (s *Session) readRTCP(sender *webrtc.RTPSender) {
	for {
		packets, _, err := sender.ReadRTCP()
		if err != nil {
			return
		}
		for _, packet := range packets {
			switch packet.(type) {
			case *rtcp.PictureLossIndication, *rtcp.FullIntraRequest:
				if cb := s.keyframe.Load(); cb != nil {
					(*cb)()
				}
			}
		}
	}
}

// drain reads a track nothing consumes, so its packets do not pile up.
func drain(track *webrtc.TrackRemote) {
	buf := make([]byte, 1500)
	for {
		if _, _, err := track.Read(buf); err != nil {
			return
		}
	}
}

func (s *Session) wasMine(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.past[id]
}

// reconnectAttempt asks the supervisor for a rejoin on behalf of one join. A
// failure raised by a join already torn down says nothing about the session.
func (s *Session) reconnectAttempt(gen *generation) {
	if s.closed.Load() || gen.isDone() {
		return
	}
	// Never "reconnecting": a rejoin's own NotifyReconnect runs while the flag
	// is still set, and a join lost in that window would be dropped for good.
	// The generation guard above already filters joins torn down by a rejoin.
	s.Request(s.closed.Load(), false)
}

// Reconnect asks the session to rejoin the call; upper layers call it when a
// liveness probe declares the path dead.
func (s *Session) Reconnect(reason string) {
	if s.closed.Load() {
		return
	}
	logger.Debugf("dion: reconnect requested: %s", reason)
	s.Request(s.closed.Load(), s.reconnecting.Load())
}

// reconnect tears the old join down - the call never holds two of ours - then
// joins again as a fresh guest from the provider.
func (s *Session) reconnect(ctx context.Context) error {
	if s.closed.Load() {
		return ErrSessionClosed
	}
	s.reconnecting.Store(true)
	defer s.reconnecting.Store(false)

	s.mu.Lock()
	gen := s.gen
	s.gen = nil
	s.mu.Unlock()
	if gen != nil {
		if gen.server && !gen.callEnded.Load() {
			gen.leaveShare()
		}
		gen.teardown()
	}
	if s.cfg.Refresh != nil {
		creds, err := s.cfg.Refresh(ctx)
		if err != nil {
			return fmt.Errorf("refresh credentials: %w", err)
		}
		s.adopt(creds)
	}
	if err := s.Connect(ctx); err != nil {
		return err
	}
	s.NotifyReconnect()
	return nil
}

// Send is unsupported: the payload rides the video transport.
func (s *Session) Send([]byte) error { return ErrSendUnsupported }

// CanSend reports whether the peer connection is connected.
func (s *Session) CanSend() bool {
	s.mu.Lock()
	gen := s.gen
	s.mu.Unlock()
	return gen != nil && gen.connectedNow()
}

// SubscriberCanSend mirrors CanSend: one peer connection carries both ways.
func (s *Session) SubscriberCanSend() bool { return s.CanSend() }

// GetBufferedAmount is the video transport's to answer.
func (s *Session) GetBufferedAmount() uint64 { return 0 }

// WatchConnection services the session's reconnect requests until ctx ends or
// the session closes.
func (s *Session) WatchConnection(ctx context.Context) {
	s.Watch(ctx, s.closeCh)
}

// signalEnded ends the session for good, once.
func (s *Session) signalEnded(reason string) {
	s.endOnce.Do(func() { s.SignalEnded(reason) })
	s.closed.Store(true)
	s.closeOnce.Do(func() { close(s.closeCh) })
}

// Close leaves the call and frees the peer connection. A closed session
// refuses every later reconnect request.
func (s *Session) Close() error {
	s.closed.Store(true)
	s.mu.Lock()
	gen := s.gen
	s.gen = nil
	s.mu.Unlock()
	if gen != nil {
		// A server going away says so, so DION drops its screen share at once
		// instead of listing a ghost until it times the session out.
		if gen.server && !gen.callEnded.Load() && gen.isReady() {
			gen.leaveShare()
		}
		gen.teardown()
	}
	s.closeOnce.Do(func() { close(s.closeCh) })
	return nil
}
