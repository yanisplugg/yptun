package gate

import (
	"context"
	"errors"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"

	"gopkg.in/yaml.v3"

	"github.com/openlibrecommunity/olcrtc/internal/engine/jitsi"
	"github.com/openlibrecommunity/olcrtc/internal/testhooks"
)

// ai-generated: whole file, the ktalk leg of the gate and its relay cell S8.

// A made-up room link: the space is acme, the room abcdefghijkl.
const fakeKTalk = "https://acme.ktalk.ru/abcdefghijkl"

var ktalkPair = Pair{providerKtalk, transportData}

func ktalkTarget(t *testing.T, rooms ...string) *LocalTarget {
	t.Helper()
	lt, err := NewLocalTarget(LocalOptions{
		WorkDir: t.TempDir(), Providers: []string{"ktalk"}, Transports: []string{"datachannel"},
		KTalkRooms: rooms,
	})
	if err != nil {
		t.Fatal(err)
	}
	return lt
}

func TestKTalkCarriesTheDataChannelAndTakesItsRoomFromThePool(t *testing.T) {
	second := "https://acme.ktalk.ru/mnopqrstuvwx"
	lt := ktalkTarget(t, fakeKTalk, second)
	if got := lt.Pairs(); !slices.Equal(got, []Pair{{"ktalk", "datachannel"}}) {
		t.Fatalf("Pairs = %v, want ktalk/datachannel alone", got)
	}
	lt.opts.RunNumber = 1
	room, err := lt.room(context.Background(), "ktalk")
	if err != nil || room != second {
		t.Fatalf("room = %q %v, want the pool entry of the run, as given", room, err)
	}
	if !slices.Contains(localProviders(), "ktalk") {
		t.Fatalf("localProviders = %v, want ktalk in the default walk", localProviders())
	}
	for _, transport := range []string{"videochannel", "seichannel", "vp8channel"} {
		_, err := NewLocalTarget(LocalOptions{
			WorkDir: t.TempDir(), Providers: []string{"ktalk"}, Transports: []string{transport},
		})
		if !errors.Is(err, ErrLocalOptions) {
			t.Errorf("ktalk with %s: err = %v, want a plan refused", transport, err)
		}
	}
}

func TestAnEmptyKTalkPoolFailsThePair(t *testing.T) {
	lt := ktalkTarget(t)
	_, err := lt.room(context.Background(), "ktalk")
	if !errors.Is(err, ErrPoolRoom) {
		t.Fatalf("an empty pool: err = %v, want %v", err, ErrPoolRoom)
	}
	if !strings.HasPrefix(err.Error(), "ktalk:") {
		t.Fatalf("an empty pool: err = %q does not open with the provider", err)
	}
}

func TestS8AppliesOnlyToTheTalkPairInTheCliFlavourOnTheLocalTarget(t *testing.T) {
	local := ktalkTarget(t, fakeKTalk)
	if !relayPath(local, ktalkPair, cliFlavour) {
		t.Error("S8 does not apply to ktalk/datachannel, cli, local")
	}
	if relayPath(local, ktalkPair, mobileFlavour) {
		t.Error("S8 applies to the mobile flavour")
	}
	if relayPath(local, Pair{providerJitsi, transportData}, cliFlavour) {
		t.Error("S8 applies to jitsi/datachannel")
	}
	if relayPath(&LinkTarget{}, ktalkPair, cliFlavour) {
		t.Error("S8 applies to a link target")
	}
	if got := scenario(t, "S8"); got.Name != "relay path" {
		t.Errorf("S8 is named %q, want relay path", got.Name)
	}
}

func TestTheTalkPairRunsTheLoadCells(t *testing.T) {
	if !loadPair(ktalkTarget(t, fakeKTalk), ktalkPair, mobileFlavour) {
		t.Fatal("ktalk/datachannel does not run S1-S5 and S7 with the mobile flavour")
	}
}

func TestRenderClientConfig(t *testing.T) {
	key := strings.Repeat("ab", 32)
	ep := Endpoint{Provider: "ktalk", Transport: "datachannel", Room: fakeKTalk, Key: key,
		Channel: "gate-000000000001", DNS: "8.8.8.8:53"}
	want := `mode: cnc
auth: { provider: ktalk }
room: { id: "https://acme.ktalk.ru/abcdefghijkl", channel: "gate-000000000001" }
crypto: { key: "` + key + `" }
net: { transport: datachannel, dns: "8.8.8.8:53" }
socks: { host: 127.0.0.1, port: 10808 }
debug: true
`
	if got := RenderClientConfig(ep, 10808); got != want {
		t.Fatalf("config:\n%s\nwant:\n%s", got, want)
	}
	ep.DTLSProfile = "chrome-linux-138-compat-v1"
	got := RenderClientConfig(ep, 10808)
	if !strings.Contains(got, `dtls: { profile: "chrome-linux-138-compat-v1" }`+"\ndebug: true\n") {
		t.Fatalf("a DTLS profile does not reach the client's config:\n%s", got)
	}
}

func TestOnlyTheRelayClientGetsTheHook(t *testing.T) {
	base := []string{"PATH=/x", "OLCRTC_TEST_ICE_RELAY=turns443", "OLCRTC_TEST_JITSI_RELAY_WINDOW=524288"}
	server := childEnv(base)
	if slices.ContainsFunc(server, func(e string) bool { return strings.HasPrefix(e, "OLCRTC_TEST_ICE_RELAY=") }) {
		t.Fatalf("a server child inherits the relay hook: %v", server)
	}
	client := childEnv(base, "OLCRTC_TEST_ICE_RELAY=turns443")
	n := 0
	for _, e := range client {
		if strings.HasPrefix(e, "OLCRTC_TEST_ICE_RELAY=") {
			n++
			if e != "OLCRTC_TEST_ICE_RELAY=turns443" {
				t.Errorf("the hook is %q, want turns443", e)
			}
		}
	}
	if n != 1 {
		t.Fatalf("the relay client has %d hook entries, want exactly one: %v", n, client)
	}
	// The window hook (Task 5) reaches both children when the gate has it.
	for name, env := range map[string][]string{"server": server, "relay client": client} {
		if !slices.Contains(env, "OLCRTC_TEST_JITSI_RELAY_WINDOW=524288") {
			t.Errorf("the %s lost the window hook: %v", name, env)
		}
	}
	if !slices.Contains(server, "PATH=/x") {
		t.Fatalf("the rest of the environment is not kept: %v", server)
	}
}

func TestS8Verdict(t *testing.T) {
	good := Metrics{MetricRelayPair: 1, MetricRelayPullOK: 6, MetricRelayPullTotal: 6, MetricPushOK: 1, MetricFrameGaps: 0}
	if f := Evaluate("S8", good, Local); len(f) != 0 {
		t.Fatalf("a good cell fails: %v", f)
	}
	for _, tc := range []struct{ key, want string }{
		{MetricRelayPair, "relay_pair"}, {MetricRelayPullOK, "relay_pull_ok"}, {MetricFrameGaps, "frame_gaps"},
	} {
		bad := Metrics{}
		for k, v := range good {
			bad[k] = v
		}
		bad[tc.key] = map[string]float64{MetricRelayPair: 0, MetricRelayPullOK: 5, MetricFrameGaps: 1}[tc.key]
		f := Evaluate("S8", bad, Local)
		if len(f) != 1 || !strings.Contains(f[0], tc.want) {
			t.Errorf("%s missed: failures = %v, want one naming it", tc.key, f)
		}
	}
	missing := Metrics{MetricRelayPair: 1, MetricRelayPullOK: 6, MetricRelayPullTotal: 6, MetricPushOK: 1}
	f := Evaluate("S8", missing, Local)
	if len(f) != 1 || f[0] != "frame_gaps not measured" {
		t.Fatalf("a missing frame_gaps: failures = %v, want it not measured", f)
	}
}

func writeLog(t *testing.T, lines ...string) string {
	t.Helper()
	path := filepath.Join(t.TempDir(), "x.log")
	if err := os.WriteFile(path, []byte(strings.Join(lines, "\n")+"\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	return path
}

// The cell exists to cross the TCP relay leg: a child that ran without the
// hook, and so connected over any pair, must not pass it.
func TestRelayPairNeedsTheHookLineAsWellAsThePair(t *testing.T) {
	pair := "2026/12/03 10:00:00 jitsi: " + jitsi.RelayPairLog
	hook := "2026/12/03 10:00:00 " + testhooks.ICERelayLine
	for _, tc := range []struct {
		name string
		log  []string
		want float64
	}{
		{"the pair line alone", []string{pair}, 0},
		{"the hook line alone", []string{hook}, 0},
		{"both", []string{hook, "noise", pair}, 1},
		{"neither", []string{"noise"}, 0},
	} {
		if got := relayPairFlag(writeLog(t, tc.log...)); got != tc.want {
			t.Errorf("%s: relay_pair = %v, want %v", tc.name, got, tc.want)
		}
	}
	if got := relayPairFlag(filepath.Join(t.TempDir(), "none.log")); got != 0 {
		t.Errorf("a log that is not there: relay_pair = %v, want 0", got)
	}
}

func TestFrameGapsCountsOnlyWhatFollowsTheMark(t *testing.T) {
	gap := "jitsi bridge: " + jitsi.FrameGapLog + " - starting over"
	server := writeLog(t, gap, "noise")
	at := markLog(Endpoint{ServerLog: server})
	f, err := os.OpenFile(server, os.O_APPEND|os.O_WRONLY, 0o600)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := f.WriteString(gap + "\nnoise\n" + gap + "\n"); err != nil {
		t.Fatal(err)
	}
	_ = f.Close()
	if got, err := frameGaps("", server, at); err != nil || got != 2 {
		t.Fatalf("frame gaps = %d, want the 2 after the mark", got)
	}
	client := writeLog(t, gap, gap)
	if got, err := frameGaps(client, server, at); err != nil || got != 4 {
		t.Fatalf("frame gaps = %d, want the relay client's 2 and the server's 2", got)
	}
}

func TestS8NeedsARelayClient(t *testing.T) {
	_, err := runS8(context.Background(), &Env{})
	if !errors.Is(err, ErrNoRelayClient) {
		t.Fatalf("err = %v, want %v", err, ErrNoRelayClient)
	}
}

// The relay client is a child of the gate's tagged binary: it gets the hook
// and a config it alone can read, its SOCKS address comes from its own log,
// and what it leaves behind is a scrubbed log.
func TestTheRelayClientRunsWithTheHookAndLeavesAScrubbedLog(t *testing.T) {
	t.Setenv("OLCRTC_TEST_ICE_RELAY", "a-mistyped-mode-of-the-gate-process")
	work, dir := t.TempDir(), t.TempDir()
	lt := fakeLocal(t, work, LocalOptions{
		Providers: []string{"ktalk"}, Transports: []string{"datachannel"}, KTalkRooms: []string{fakeKTalk},
	}, `trap 'echo "leaving"; exit 0' TERM
echo "hook $OLCRTC_TEST_ICE_RELAY"; echo "private targets [$OLCRTC_TEST_ALLOW_PRIVATE_TARGETS]"
echo "SOCKS5 server listening on 127.0.0.1:1"
i=0; while [ "$i" -lt 600 ]; do sleep 0.05; i=$((i+1)); done`)
	key := strings.Repeat("ab", 32)
	ep := Endpoint{Provider: "ktalk", Transport: "datachannel", Room: fakeKTalk, Key: key,
		Channel: "gate-000000000001", DNS: "8.8.8.8:53"}
	tun, rawLog, err := lt.startRelayClient(context.Background(), ep, dir)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(tun.Stop)
	host, port, err := net.SplitHostPort(tun.SocksAddr)
	if err != nil || host != "127.0.0.1" || port == "0" || port == "" {
		t.Fatalf("SocksAddr = %q (%v), want a loopback address with the port the config named", tun.SocksAddr, err)
	}
	raw := readTargetFile(t, rawLog)
	if !strings.Contains(raw, "mode: cnc") || !strings.Contains(raw, "port: "+port) {
		t.Fatalf("the child's config does not name the client mode and its port:\n%s", raw)
	}
	if !strings.Contains(raw, "hook turns443") || !strings.Contains(raw, "private targets []") {
		t.Fatalf("the child's environment:\n%s", raw)
	}
	dirInfo, err := os.Stat(filepath.Dir(rawLog))
	if err != nil || dirInfo.Mode().Perm() != 0o700 {
		t.Fatalf("the relay client's directory: %v %v, want 0700", dirInfo, err)
	}
	for _, name := range []string{rawLog, filepath.Join(filepath.Dir(rawLog), "srv.yaml")} {
		if info, err := os.Stat(name); err != nil || info.Mode().Perm() != 0o600 {
			t.Fatalf("%s: %v %v, want 0600", name, info, err)
		}
	}
	tun.Stop()
	kept := readTargetFile(t, filepath.Join(dir, "relay-client.log"))
	for _, secret := range []string{"acme", "abcdefghijkl", key, "gate-000000000001"} {
		if strings.Contains(kept, secret) {
			t.Errorf("the kept log holds %q:\n%s", secret, kept)
		}
	}
	if !strings.Contains(kept, "leaving") {
		t.Errorf("the child was not stopped with SIGTERM:\n%s", kept)
	}
	if _, err := os.Stat(filepath.Dir(rawLog)); !os.IsNotExist(err) {
		t.Errorf("the private directory is still there: %v", err)
	}
}

// The CI requires the Kontur Talk pool, masks each link, its host, the host's
// first label and its room before any step can echo them, and hands it to
// every gate step.
func TestCIRequiresAndMasksTheKTalkPool(t *testing.T) {
	b, err := os.ReadFile(filepath.Join("..", "..", ".github", "workflows", "ci.yml"))
	if err != nil {
		t.Fatal(err)
	}
	ci := string(b)
	for _, want := range []string{
		"require GATE_KTALK_ROOMS ",
		`done < <(entries "$GATE_KTALK_ROOMS")`,
		"s|^[A-Za-z]+://||; s|[/?#].*||",
		"GATE_KTALK_ROOMS: ${{ secrets.GATE_KTALK_ROOMS }}",
	} {
		if !strings.Contains(ci, want) {
			t.Errorf("ci.yml lacks %q", want)
		}
	}
	if n := strings.Count(ci, "OLCRTC_GATE_KTALK_ROOMS: ${{ secrets.GATE_KTALK_ROOMS }}"); n != 3 {
		t.Errorf("ci.yml hands the ktalk pool to %d gate steps, want 3", n)
	}
	if strings.Index(ci, `done < <(entries "$GATE_KTALK_ROOMS")`) > strings.Index(ci, "name: Run the gate, cli flavour (default build)") {
		t.Error("the ktalk entries are masked after a step that could echo them")
	}
}

// S8 moves about 65 MiB over a TCP relay leg: it is a bulk cell, with the
// longer deadline S2 and S3 have. One place says which cells are bulk.
func TestS8IsABulkCellWithTheLongerDeadline(t *testing.T) {
	for id, want := range map[string]time.Duration{
		"S0": cellDeadline, "S1": cellDeadline, "S4": cellDeadline, "S7": cellDeadline,
		"S2": 2 * cellDeadline, "S3": 2 * cellDeadline, "S8": 2 * cellDeadline,
	} {
		if got := deadlineFor(id); got != want {
			t.Errorf("deadline of %s = %s, want %s", id, got, want)
		}
	}
}

// relayEnv is a cell's env for S8 with a relay client that is a fake SOCKS
// relay in front of the loopback origin and a log of the given text.
func relayEnv(t *testing.T, clientLog, serverLog string) *Env {
	t.Helper()
	env, _ := directEnv(t)
	socks := startFakeSocks(t, nil)
	if clientLog != "" {
		clientLog = writeLog(t, clientLog)
	} else {
		clientLog = filepath.Join(t.TempDir(), "missing-client.log")
	}
	if serverLog != "" {
		serverLog = writeLog(t, serverLog)
	} else {
		serverLog = filepath.Join(t.TempDir(), "missing-server.log")
	}
	env.Endpoint = Endpoint{ServerLog: serverLog}
	env.RelayClient = func(context.Context, Endpoint) (*Tunnel, string, error) {
		return &Tunnel{SocksAddr: socks.addr(), Stop: func() {}}, clientLog, nil
	}
	return env
}

func relayLogText() string {
	return "x jitsi: " + jitsi.RelayPairLog + "\n" + testhooks.ICERelayLine
}

// A log that cannot be read is not "no gaps": the metric is left out, the
// verdict fails it as not measured and the cell says which log it was.
func TestAnUnreadableLogIsNotNoFrameGaps(t *testing.T) {
	for _, tc := range []struct {
		name, client, server, logged string
	}{
		{"the server's log", relayLogText(), "", "server log"},
		{"the relay client's log", "", "noise", "relay client log"},
	} {
		env := relayEnv(t, tc.client, tc.server)
		var said []string
		env.Logf = func(format string, args ...any) { said = append(said, fmt.Sprintf(format, args...)) }
		m, err := runS8(context.Background(), env)
		if err != nil {
			t.Fatalf("%s: %v", tc.name, err)
		}
		if _, ok := m[MetricFrameGaps]; ok {
			t.Errorf("%s unreadable: frame_gaps = %v, want it left out", tc.name, m[MetricFrameGaps])
		}
		if f := Evaluate("S8", m, Local); !slices.Contains(f, "frame_gaps not measured") {
			t.Errorf("%s unreadable: failures = %v, want frame_gaps not measured", tc.name, f)
		}
		if !strings.Contains(strings.Join(said, "\n"), tc.logged) {
			t.Errorf("%s unreadable: the cell says %q, want it to name the %s", tc.name, said, tc.logged)
		}
	}
	m, err := runS8(context.Background(), relayEnv(t, relayLogText(), "noise"))
	if err != nil {
		t.Fatal(err)
	}
	if v, ok := m[MetricFrameGaps]; !ok || v != 0 {
		t.Errorf("both logs read: frame_gaps = %v %t, want a measured 0", v, ok)
	}
	if f := Evaluate("S8", m, Local); len(f) != 0 {
		t.Errorf("a clean relay cell fails: %v", f)
	}
}

// The mask block of the CI's first step is run for real, with the other
// pools unset, on made-up entries, and the values it asks the runner to mask
// are read back.
func TestTheKTalkMaskBlockMasksEveryFormInBothCases(t *testing.T) {
	bash, err := exec.LookPath("bash")
	if err != nil {
		t.Skip("no bash on the PATH")
	}
	raw, err := os.ReadFile(filepath.Join("..", "..", ".github", "workflows", "ci.yml"))
	if err != nil {
		t.Fatal(err)
	}
	var wf struct {
		Jobs map[string]struct {
			Steps []struct {
				Name string `yaml:"name"`
				Run  string `yaml:"run"`
			} `yaml:"steps"`
		} `yaml:"jobs"`
	}
	if err := yaml.Unmarshal(raw, &wf); err != nil {
		t.Fatal(err)
	}
	script := ""
	for _, st := range wf.Jobs["gate-local"].Steps {
		if st.Name == "Mask and require the secrets" {
			script = st.Run
		}
	}
	if script == "" {
		t.Fatal("the mask step is not in the gate-local job")
	}
	mixed := "https://Acme.ktalk.ru/AbcdEfghijkl"
	lower := "https://acme.ktalk.ru/abcdefghijkl"
	for _, tc := range []struct {
		name, pool string
		want       []string
	}{
		{"capitals", mixed, []string{mixed, "Acme.ktalk.ru", "acme.ktalk.ru", "Acme", "acme", "AbcdEfghijkl", "abcdefghijkl"}},
		{"lower case", lower, []string{lower, "acme.ktalk.ru", "acme", "abcdefghijkl"}},
		{"no scheme", "acme.ktalk.ru/abcdefghijkl", []string{"acme.ktalk.ru/abcdefghijkl", "acme.ktalk.ru", "acme", "abcdefghijkl"}},
		{"a query and a trailing slash", lower + "/?x=1", []string{lower + "/?x=1", "acme.ktalk.ru", "acme", "abcdefghijkl"}},
		{"a room of two characters is not masked alone", "https://acme.ktalk.ru/ab", []string{"https://acme.ktalk.ru/ab", "acme.ktalk.ru", "acme"}},
		{"blanks and a trailing comma", " ,\n ,", nil},
		{"two entries", lower + ",\n" + mixed + ",", []string{lower, mixed, "acme.ktalk.ru", "Acme.ktalk.ru", "acme", "Acme", "abcdefghijkl", "AbcdEfghijkl"}},
	} {
		cmd := exec.Command(bash, "-c", script)
		cmd.Env = []string{"PATH=" + os.Getenv("PATH"), "GATE_KTALK_ROOMS=" + tc.pool}
		out, _ := cmd.Output() // the require lines for the unset pools exit 0; only stdout is read
		var got []string
		for _, line := range strings.Split(string(out), "\n") {
			if v, ok := strings.CutPrefix(line, "::add-mask::"); ok {
				got = append(got, v)
			}
		}
		slices.Sort(got)
		got = slices.Compact(got)
		want := slices.Clone(tc.want)
		slices.Sort(want)
		if !slices.Equal(got, want) {
			t.Errorf("%s: the block masks %q, want %q", tc.name, got, want)
		}
	}
}
