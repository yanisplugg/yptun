// Portions adapted from kulikov0/whitelist-bypass (MIT), relay/dion.

package dion

import (
	"fmt"

	"github.com/pion/webrtc/v4"
)

// DION's names for a line's kind and direction in the offer's layout.
const (
	ctypeVideo         = "Video"
	ctypeAudio         = "Audio"
	ctypeScreenSharing = "ScreenSharing"
	dirSendOnly        = "SendOnly"
	dirRecvOnly        = "RecvOnly"
)

// Mids of the lines the engine puts its own tracks and receives on.
const (
	cameraSendMid = 12 // the client publishes here
	screenSendMid = 13 // the server publishes here, as a screen share
	screenRecvMid = 14 // the client receives the server's screen share here
	audioRecvMid  = 9
)

// slotMids are the camera slots a server receives its peers on, in the order
// it hands them out: 1 to 8, then 0.
//
//nolint:gochecknoglobals // constant layout, read only
var slotMids = []int{1, 2, 3, 4, 5, 6, 7, 8, 0}

type linePlan struct {
	kind  webrtc.RTPCodecType
	dir   webrtc.RTPTransceiverDirection
	ctype string
}

// layout is the fixed 17-line offer Chrome makes for DION's SFU; pion gives
// each line the mid of its index.
//
//nolint:gochecknoglobals // constant layout, read only
var layout = func() []linePlan {
	recvVideo := linePlan{webrtc.RTPCodecTypeVideo, webrtc.RTPTransceiverDirectionRecvonly, ctypeVideo}
	l := make([]linePlan, 0, 17)
	for range 9 {
		l = append(l, recvVideo)
	}
	return append(l,
		linePlan{webrtc.RTPCodecTypeAudio, webrtc.RTPTransceiverDirectionRecvonly, ctypeAudio},           // 9
		linePlan{webrtc.RTPCodecTypeAudio, webrtc.RTPTransceiverDirectionSendonly, ctypeAudio},           // 10
		linePlan{webrtc.RTPCodecTypeAudio, webrtc.RTPTransceiverDirectionSendonly, "AudioScreenSharing"}, // 11
		linePlan{webrtc.RTPCodecTypeVideo, webrtc.RTPTransceiverDirectionSendonly, ctypeVideo},           // 12
		linePlan{webrtc.RTPCodecTypeVideo, webrtc.RTPTransceiverDirectionSendonly, ctypeScreenSharing},   // 13
		linePlan{webrtc.RTPCodecTypeVideo, webrtc.RTPTransceiverDirectionRecvonly, ctypeScreenSharing},   // 14
		recvVideo, // 15
		linePlan{webrtc.RTPCodecTypeVideo, webrtc.RTPTransceiverDirectionRecvonly, "Padding"}, // 16
	)
}()

// dataChannels are the five negotiated channels the web client opens.
//
//nolint:gochecknoglobals // constant layout, read only
var dataChannels = []dataChannelDesc{
	{ID: 0, Label: "vad"},
	{ID: 1, Label: "stats"},
	{ID: 2, Label: "speed"},
	{ID: 3, Label: "video_quality"},
	{ID: 4, Label: "media_messages"},
}

// peer is a peer connection laid out as DION expects.
type peer struct {
	pc           *webrtc.PeerConnection
	transceivers []*webrtc.RTPTransceiver
}

// buildPeer opens the peer connection on api with DION's ICE servers, adds the
// 17 lines in order and the five data channels.
func buildPeer(api *webrtc.API, servers []webrtc.ICEServer) (*peer, error) {
	pc, err := api.NewPeerConnection(webrtc.Configuration{
		ICEServers:    servers,
		BundlePolicy:  webrtc.BundlePolicyMaxBundle,
		RTCPMuxPolicy: webrtc.RTCPMuxPolicyRequire,
	})
	if err != nil {
		return nil, fmt.Errorf("dion: new peer connection: %w", err)
	}
	p := &peer{pc: pc, transceivers: make([]*webrtc.RTPTransceiver, 0, len(layout))}
	for i, l := range layout {
		tr, err := pc.AddTransceiverFromKind(l.kind, webrtc.RTPTransceiverInit{Direction: l.dir})
		if err != nil {
			_ = pc.Close()
			return nil, fmt.Errorf("dion: line %d (%s %s): %w", i, l.kind, l.dir, err)
		}
		p.transceivers = append(p.transceivers, tr)
	}
	negotiated := true
	for _, d := range dataChannels {
		id := uint16(d.ID) //nolint:gosec // 0..4
		if _, err := pc.CreateDataChannel(d.Label, &webrtc.DataChannelInit{Negotiated: &negotiated, ID: &id}); err != nil {
			_ = pc.Close()
			return nil, fmt.Errorf("dion: data channel %s: %w", d.Label, err)
		}
	}
	return p, nil
}

// descriptors names each line by the mid pion gave it; call after
// SetLocalDescription.
func (p *peer) descriptors() ([]transceiverDesc, error) {
	if len(p.transceivers) != len(layout) {
		return nil, fmt.Errorf("%w: %d lines, want %d", ErrLayoutDrift, len(p.transceivers), len(layout))
	}
	out := make([]transceiverDesc, 0, len(layout))
	for i, tr := range p.transceivers {
		mid := tr.Mid()
		if mid == "" {
			return nil, fmt.Errorf("%w: line %d has no mid yet", ErrLayoutDrift, i)
		}
		out = append(out, transceiverDesc{
			TransceiverID: mid,
			Direction:     directionToDion(layout[i].dir),
			Ctype:         layout[i].ctype,
		})
	}
	return out, nil
}

func directionToDion(d webrtc.RTPTransceiverDirection) string {
	switch d {
	case webrtc.RTPTransceiverDirectionSendonly:
		return dirSendOnly
	case webrtc.RTPTransceiverDirectionRecvonly:
		return dirRecvOnly
	case webrtc.RTPTransceiverDirectionSendrecv:
		return "SendRecv"
	case webrtc.RTPTransceiverDirectionInactive:
		return "Inactive"
	case webrtc.RTPTransceiverDirectionUnknown:
		return "Unknown"
	}
	return "Unknown"
}

// createOffer makes the offer, sets it, and returns the envelope DION takes
// with the line descriptors.
func (p *peer) createOffer() (string, []transceiverDesc, error) {
	offer, err := p.pc.CreateOffer(nil)
	if err != nil {
		return "", nil, fmt.Errorf("dion: offer: %w", err)
	}
	if err = p.pc.SetLocalDescription(offer); err != nil {
		return "", nil, fmt.Errorf("dion: local description: %w", err)
	}
	descs, err := p.descriptors()
	if err != nil {
		return "", nil, err
	}
	env, err := zipEncode(sdpEnvelope{Type: "offer", SDP: offer.SDP})
	if err != nil {
		return "", nil, err
	}
	return env, descs, nil
}

// applyAnswer sets the answer's SDP, already unwrapped by the signalling
// reader, as the remote description.
func (p *peer) applyAnswer(sdp string) error {
	if err := p.pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeAnswer, SDP: sdp}); err != nil {
		return fmt.Errorf("dion: remote description: %w", err)
	}
	return nil
}
