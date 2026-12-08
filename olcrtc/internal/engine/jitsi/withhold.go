package jitsi

import (
	"io"
	"net/url"
	"strings"
	"time"

	"github.com/zarazaex69/j"
)

// ai-generated: whole file (Kontur Talk engine, Task 4): nothing a session
// writes to a log or returns as an error names its space, room, conference
// or token.

const (
	withheldSignal     = "<signal>"
	withheldToken      = "<token>"
	withheldConference = "<conference>"
	withheldSpace      = "<space>"
	// theRoom stands for the host and the room of a signal session in a line.
	theRoom = "the room"
	// theSpace stands for the host in a line that names a domain.
	theSpace = "the space"

	signalTokenParam = "sessionToken"
	quietLeaveWait   = 5 * time.Second
	quietLeaveGrace  = 200 * time.Millisecond
)

// withheldError is an error whose text had the session's secrets taken out
// and whose cause is still reachable through errors.Is and errors.As.
type withheldError struct {
	msg string
	err error
}

func (e withheldError) Error() string { return e.msg }
func (e withheldError) Unwrap() error { return e.err }

// where names the target of a join for a log line: host and room as ever
// for a plain session, "the room" for a signal session.
func (s *Session) where() string {
	host, room, signal := s.target()
	if signal == "" {
		return host + "/" + room
	}
	return theRoom
}

// signalSession reports whether the session joins through a signalling URL.
func (s *Session) signalSession() bool {
	_, _, signal := s.target()
	return signal != ""
}

// colibriText is a bridge URL as a log line may show it: the URL for a
// plain session; only whether there is one for a signal session, since the
// URL holds the space's host.
func (s *Session) colibriText(ws string) string {
	if !s.signalSession() {
		return ws
	}
	if ws == "" {
		return "none"
	}
	return "set"
}

// withhold returns err as is for a plain session, and for a signal session
// an error with the signalling URL, the token (as it stands and
// query-escaped), the conference, the host and the host's first label taken
// out. nil stays nil; a withheld error withheld again reads the same.
func (s *Session) withhold(err error) error {
	if err == nil {
		return nil
	}
	host, room, signal := s.target()
	if signal == "" {
		return err
	}
	msg := err.Error()
	// The whole URL first: it holds the token, the host and the room.
	msg = replaceNonEmpty(msg, signal, withheldSignal)
	if u, perr := url.Parse(signal); perr == nil {
		if tok := u.Query().Get(signalTokenParam); tok != "" {
			msg = replaceNonEmpty(msg, url.QueryEscape(tok), withheldToken)
			msg = replaceNonEmpty(msg, tok, withheldToken)
		}
	}
	msg = replaceNonEmpty(msg, room, withheldConference)
	msg = replaceNonEmpty(msg, host, withheldSpace)
	label, _, _ := strings.Cut(host, ".")
	msg = replaceNonEmpty(msg, label, withheldSpace)
	return withheldError{msg: msg, err: err}
}

func replaceNonEmpty(s, old, replacement string) string {
	if old == "" {
		return s
	}
	return strings.ReplaceAll(s, old, replacement)
}

// mucLeaver is the part of the library's XMPP connection a quiet close uses.
type mucLeaver interface {
	LeaveMUCWait(room string, timeout time.Duration) error
	LeaveMUC(room string) error
	Close() error
}

// quietClose ends a library session the way the library's Close does, step
// for step, without the log lines that name the room: it closes the bridge,
// leaves the room (confirmed within five seconds, else fire and forget with
// a short grace) and closes the connection. It logs nothing.
func quietClose(bridge io.Closer, conn mucLeaver, roomJID string) {
	if bridge != nil {
		_ = bridge.Close()
	}
	if room, _, _ := strings.Cut(roomJID, "@"); room != "" {
		if err := conn.LeaveMUCWait(room, quietLeaveWait); err != nil {
			_ = conn.LeaveMUC(room)
			time.Sleep(quietLeaveGrace)
		}
	}
	_ = conn.Close()
}

// closeJSession is the one place the engine ends a library session. A signal
// session ends quietly, because the library's Close logs the room.
func (s *Session) closeJSession(jSess *j.Session) {
	if !s.signalSession() {
		_ = jSess.Close()
		return
	}
	var bridge io.Closer
	if b := jSess.Bridge(); b != nil {
		bridge = b
	}
	quietClose(bridge, jSess.Conn, jSess.RoomJID)
}
