package dion

import (
	"encoding/json"
	"strconv"
	"strings"
)

// The signalling trace: under the debug switch, one line per frame in and
// out of the socket. A line is built only from the fields named here, never
// from a frame's raw text: a frame can carry a room's slug, an event id, a
// token, ICE credentials, an SDP, candidates, names and addresses, and none
// of those fields is read.

const (
	// shownID is how much of a session id a trace line shows.
	shownID = 8
	// shownText bounds a method name or an error message in a trace line.
	shownText = 64

	tracePrefixIn  = "dion: sig in "
	tracePrefixOut = "dion: sig out "
)

// traceFields are the only params fields a trace line reads.
type traceFields struct {
	SessionID     string `json:"session_id"`
	TransceiverID string `json:"transceiver_id"`
	CamState      *bool  `json:"cam_state"`
	State         *bool  `json:"state"`
}

// traceIn is the line for a frame read from the socket; ev is what it
// decoded to (nil when nothing), self this join's session.
func traceIn(f frame, ev sigEvent, self string) string {
	line := tracePrefixIn + traceText(f.Method, false)
	switch {
	case f.Error != nil:
		line += " code=" + strconv.Itoa(f.Error.Code) + " msg=\"" + traceText(f.Error.Message, true) + "\""
	case strings.Contains(f.Method, ":response:"):
		line += " code=0"
	}
	if sp, ok := ev.(speakers); ok {
		return line + traceSpeakers(sp, self)
	}
	return line + traceParams(f.Params)
}

// traceOut is the line for a frame written to the socket, raw as sent.
func traceOut(method string, raw []byte) string {
	line := tracePrefixOut + traceText(method, false)
	switch method {
	case methodGetVideo:
		line += " kind=camera"
	case methodGetScreen:
		line += " kind=screen"
	}
	var f struct {
		Params json.RawMessage `json:"params"`
	}
	if json.Unmarshal(raw, &f) != nil {
		return line
	}
	return line + traceParams(f.Params)
}

// traceParams is the named fields of an object's params; params of any
// other shape (a zipped string) give nothing.
func traceParams(params json.RawMessage) string {
	var p traceFields
	if len(params) == 0 || params[0] != '{' || json.Unmarshal(params, &p) != nil {
		return ""
	}
	out := ""
	if p.SessionID != "" {
		out += " session=" + shortID(p.SessionID)
	}
	if p.TransceiverID != "" {
		slot := "?"
		if _, err := strconv.Atoi(p.TransceiverID); err == nil && len(p.TransceiverID) <= 3 {
			slot = p.TransceiverID
		}
		out += " slot=" + slot
	}
	if p.CamState != nil {
		out += " cam=" + strconv.FormatBool(*p.CamState)
	}
	if p.State != nil {
		out += " state=" + strconv.FormatBool(*p.State)
	}
	return out
}

// traceSpeakers is a speakers answer: how many are listed, how many have the
// camera on, and who shares: none, me (this join) or a session.
func traceSpeakers(sp speakers, self string) string {
	cams := 0
	for _, e := range sp.List {
		if e.Cam {
			cams++
		}
	}
	sharer := "none"
	switch {
	case sp.Sharer == nil:
	case self != "" && sp.Sharer.SessionID == self:
		sharer = "me"
	default:
		sharer = shortID(sp.Sharer.SessionID)
	}
	return " listed=" + strconv.Itoa(len(sp.List)) + " cam=" + strconv.Itoa(cams) + " sharer=" + sharer
}

// shortID is a session id cut to its first shownID characters.
func shortID(id string) string {
	if len(id) > shownID {
		id = id[:shownID]
	}
	return traceText(id, false)
}

// traceText keeps the characters a method name (or, with prose, an error
// message) is made of. A text longer than shownText shows only its length:
// cut short, it could end in part of a room's slug, which the gate's scrub
// would no longer recognise.
func traceText(s string, prose bool) string {
	out := make([]byte, 0, len(s))
	for i := range len(s) {
		c := s[i]
		switch {
		case c >= 'a' && c <= 'z', c >= 'A' && c <= 'Z', c >= '0' && c <= '9', c == '_', c == ':', c == '-':
		case prose && (c == ' ' || c == '.' || c == ','):
		default:
			continue
		}
		out = append(out, c)
	}
	if len(out) > shownText {
		return "(" + strconv.Itoa(len(out)) + " chars)"
	}
	return string(out)
}
