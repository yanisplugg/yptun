package jitsi

import (
	"errors"
	"go/ast"
	"go/parser"
	"go/token"
	"go/types"
	"net"
	"net/http"
	"net/url"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/zarazaex69/j"

	"github.com/openlibrecommunity/olcrtc/internal/engine"
)

// ai-generated: whole file (Kontur Talk engine, Task 4).

// A plain session's join line still names the host and the room.
// Guard: passes before and after the change.
func TestAPlainSessionLogsAsBefore(t *testing.T) {
	buf := captureLogs(t)
	ft := newFakeTalk(t, &fakeJitsi{serves: fallbackXMPPDomain})
	sess, err := New(t.Context(), engine.Config{URL: fakeTalkHost, Extra: map[string]string{credentialKeyRoom: "plainroom"}})
	if err != nil {
		t.Fatal(err)
	}
	s := sess.(*Session)
	defer func() { _ = s.Close() }()
	s.httpClient = ft.Client
	s.configJSLimits = testLimits
	_ = s.Connect(t.Context())
	want := "jitsi: joining MUC " + fakeTalkHost + "/plainroom as " + s.name + " …"
	if !strings.Contains(buf.String(), want) {
		t.Fatalf("log lacks %q:\n%s", want, buf.String())
	}
}

// secretsOfATalkSession are the strings no line may hold.
var secretsOfATalkSession = []string{"acme", "abcdefghijkl", "0123456789abcdef"}

func assertNone(t *testing.T, what, text string) {
	t.Helper()
	for _, secret := range secretsOfATalkSession {
		if strings.Contains(text, secret) {
			t.Errorf("%s names %q:\n%s", what, secret, text)
		}
	}
}

func TestNoLogLineNamesTheSpaceTheRoomTheConferenceOrTheToken(t *testing.T) {
	rows := []struct {
		name string
		set  func(*fakeTalk)
	}{
		{"the login is refused", func(*fakeTalk) {}},
		{"the upgrade is refused", func(ft *fakeTalk) { ft.RefuseUpgrade(http.StatusForbidden) }},
		{"the dial fails", func(ft *fakeTalk) { ft.FailDial() }},
	}
	for _, row := range rows {
		t.Run(row.name, func(t *testing.T) {
			buf := captureLogs(t)
			s, ft := newSignalSession(t, fakeConference, nil)
			row.set(ft)
			ctx := t.Context()
			connectErr := s.Connect(ctx)
			if connectErr == nil {
				t.Fatal("Connect succeeded")
			}
			reconnectErr := s.reconnect(ctx)
			if reconnectErr == nil {
				t.Fatal("reconnect succeeded")
			}
			_ = s.Close()
			text := buf.String()
			if !strings.Contains(text, "jitsi: rejoin failed:") {
				t.Fatalf("the rejoin's error line did not run:\n%s", text)
			}
			assertNone(t, "the log", text)
			assertNone(t, "Connect's error", connectErr.Error())
			assertNone(t, "reconnect's error", reconnectErr.Error())
		})
	}
}

func TestJoinErrorsWithholdTheRoom(t *testing.T) {
	s, ft := newSignalSession(t, fakeConference, nil)
	ft.FailDial()
	connectErr := s.Connect(t.Context())
	_, joinErr := s.joinMUC(t.Context())
	for what, err := range map[string]error{"Connect": connectErr, "joinMUC": joinErr} {
		if err == nil {
			t.Fatalf("%s succeeded", what)
		}
		assertNone(t, what+"'s error", err.Error())
		if !errors.As(err, new(*net.DNSError)) {
			t.Errorf("%s's error lost its cause: %v", what, err)
		}
	}
}

func TestWithholdMasksEachOfTheFourAndOnlyForASignalSession(t *testing.T) {
	s, _ := newSignalSession(t, fakeConference, nil)
	raw := errors.New("dial " + fakeSignal + "&room=" + fakeConference + " at " + fakeTalkHost +
		" / acme / tok-0123456789abcdef / " + url.QueryEscape("tok-0123456789abcdef"))
	got := s.withhold(raw)
	assertNone(t, "the withheld error", got.Error())
	if !errors.Is(got, raw) {
		t.Error("the cause is not reachable")
	}
	if again := s.withhold(got); again.Error() != got.Error() {
		t.Errorf("withheld again reads %q, was %q", again, got)
	}
	if s.withhold(nil) != nil {
		t.Error("nil became an error")
	}
	plain := &Session{host: fakeTalkHost, room: fakeConference}
	if got := plain.withhold(raw); errors.As(got, new(withheldError)) || got.Error() != raw.Error() {
		t.Error("a plain session's error was changed")
	}
	if plain.where() != fakeTalkHost+"/"+fakeConference || s.where() != "the room" {
		t.Errorf("where: plain %q, signal %q", plain.where(), s.where())
	}
}

type recordedLeaver struct {
	calls   []string
	waitErr error
}

func (r *recordedLeaver) LeaveMUCWait(room string, timeout time.Duration) error {
	r.calls = append(r.calls, "wait "+room+" "+timeout.String())
	return r.waitErr
}
func (r *recordedLeaver) LeaveMUC(room string) error {
	r.calls = append(r.calls, "leave "+room)
	return nil
}
func (r *recordedLeaver) Close() error { r.calls = append(r.calls, "close"); return nil }

type recordedBridge struct{ closed bool }

func (b *recordedBridge) Close() error { b.closed = true; return nil }

func TestQuietCloseLeavesTheRoomItJoinedAndSaysNothing(t *testing.T) {
	for _, tc := range []struct {
		name    string
		waitErr error
		want    []string
	}{
		{"confirmed", nil, []string{"wait " + fakeConference + " 5s", "close"}},
		{"not confirmed", errors.New("timeout"), []string{"wait " + fakeConference + " 5s", "leave " + fakeConference, "close"}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			buf := captureLogs(t)
			conn := &recordedLeaver{waitErr: tc.waitErr}
			bridge := &recordedBridge{}
			quietClose(bridge, conn, fakeConference+"@muc.meet.jitsi")
			if !bridge.closed {
				t.Error("the bridge was not closed")
			}
			if !slices.Equal(conn.calls, tc.want) {
				t.Errorf("calls %q, want %q", conn.calls, tc.want)
			}
			if buf.String() != "" {
				t.Errorf("quietClose logged %q", buf.String())
			}
		})
	}
}

func TestInstallingOverALiveTalkSessionNamesNothing(t *testing.T) {
	buf := captureLogs(t)
	s, ft := newSignalSession(t, fakeConference, nil)
	ft.AcceptJoin()
	ctx := t.Context()
	join := func() *j.Session {
		jSess, err := s.joinMUC(ctx)
		if err != nil {
			t.Fatalf("joinMUC: %v", err)
		}
		return jSess
	}
	if !s.installSession(join()) {
		t.Fatal("the first session was not installed")
	}
	if !s.installSession(join()) || ft.Leaves() != 1 {
		t.Fatalf("the second install: leaves %d, want 1", ft.Leaves())
	}
	_ = s.Close()
	if ft.Leaves() != 2 {
		t.Fatalf("after Close: leaves %d, want 2", ft.Leaves())
	}
	if s.installSession(join()) || ft.Leaves() != 3 {
		t.Fatalf("an install after Close: leaves %d, want 3", ft.Leaves())
	}
	assertNone(t, "the log", buf.String())
}

// Only closeJSession and quietClose end a library session.
func TestOnlyCloseJSessionEndsALibrarySession(t *testing.T) {
	allowed := map[string]bool{"req.Body": true, "resp.Body": true, "pc": true, "oldPC": true}
	files, err := filepath.Glob("*.go")
	if err != nil {
		t.Fatal(err)
	}
	fset := token.NewFileSet()
	found := 0
	for _, name := range files {
		if strings.HasSuffix(name, "_test.go") {
			continue
		}
		file, err := parser.ParseFile(fset, name, nil, 0)
		if err != nil {
			t.Fatal(err)
		}
		for _, decl := range file.Decls {
			fn, ok := decl.(*ast.FuncDecl)
			if !ok || fn.Body == nil || fn.Name.Name == "closeJSession" || fn.Name.Name == "quietClose" {
				continue
			}
			ast.Inspect(fn.Body, func(n ast.Node) bool {
				call, ok := n.(*ast.CallExpr)
				if !ok || len(call.Args) != 0 {
					return true
				}
				sel, ok := call.Fun.(*ast.SelectorExpr)
				if !ok || sel.Sel.Name != "Close" {
					return true
				}
				found++
				if recv := types.ExprString(sel.X); !allowed[recv] {
					t.Errorf("%s: %s calls %s.Close(); a library session ends in closeJSession",
						fset.Position(call.Pos()), fn.Name.Name, recv)
				}
				return true
			})
		}
	}
	if found == 0 {
		t.Fatal("no Close call found: the scan reads nothing")
	}
}
