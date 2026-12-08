package gate

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

// A made-up join link: the slug is the last path segment.
const fakeDion = "https://dion.vc/event/abc-def-ghi"

// dion carries the video transport alone: its guests get no data channel and
// the engine's lane is vp8channel.
func TestDionCarriesVP8ChannelAlone(t *testing.T) {
	lt, err := NewLocalTarget(LocalOptions{
		WorkDir: t.TempDir(), Providers: []string{"dion"}, Transports: []string{"vp8channel"},
		DionRooms: []string{fakeDion},
	})
	if err != nil {
		t.Fatal(err)
	}
	if got := lt.Pairs(); !slices.Equal(got, []Pair{{"dion", "vp8channel"}}) {
		t.Fatalf("Pairs = %v, want dion/vp8channel", got)
	}
	for _, transport := range []string{"datachannel", "videochannel", "seichannel"} {
		_, err := NewLocalTarget(LocalOptions{
			WorkDir: t.TempDir(), Providers: []string{"dion"}, Transports: []string{transport},
		})
		if !errors.Is(err, ErrLocalOptions) {
			t.Errorf("dion with %s: err = %v, want a plan refused", transport, err)
		}
	}
}

func TestDionRoomIsThePoolsJoinLink(t *testing.T) {
	second := "https://dion.vc/event/jkl-mno-pqr"
	lt, err := NewLocalTarget(LocalOptions{
		WorkDir: t.TempDir(), Providers: []string{"dion"}, Transports: []string{"vp8channel"},
		DionRooms: []string{fakeDion, second}, RunNumber: 3,
	})
	if err != nil {
		t.Fatal(err)
	}
	r, err := lt.room(context.Background(), "dion")
	if err != nil || r != second {
		t.Fatalf("dion room = %q %v, want the pool entry of the run, as given", r, err)
	}
	lt.opts.DionRooms = nil
	_, err = lt.room(context.Background(), "dion")
	if !errors.Is(err, ErrPoolRoom) {
		t.Fatalf("an empty pool: err = %v, want %v", err, ErrPoolRoom)
	}
	if !strings.Contains(err.Error(), "dion") {
		t.Fatalf("an empty pool: err = %q does not name the provider", err)
	}
}

func TestDionIsALoadPairInTheDefaultWalk(t *testing.T) {
	if !slices.Contains(localProviders(), "dion") {
		t.Fatalf("default walk %v lacks dion", localProviders())
	}
	lt, err := NewLocalTarget(LocalOptions{
		WorkDir: t.TempDir(), Providers: []string{"dion"}, Transports: []string{"vp8channel"},
		DionRooms: []string{fakeDion},
	})
	if err != nil {
		t.Fatal(err)
	}
	want := make([]string, 0, 8)
	want = append(want, "dion/vp8channel/cli/S0", "dion/vp8channel/mobile/S0")
	for _, id := range []string{"S1", "S2", "S3", "S4", "S5", "S7"} {
		want = append(want, "dion/vp8channel/mobile/"+id)
	}
	if got := planned(lt, "cli", "mobile"); !slices.Equal(got, want) {
		t.Fatalf("plan:\n%q\nwant\n%q", got, want)
	}
}

func TestEndpointSecretsWithholdTheDionSlug(t *testing.T) {
	ep := Endpoint{Provider: "dion", Transport: "vp8channel", Room: fakeDion, Key: "k"}
	got := ep.Secrets()
	for _, want := range []string{fakeDion, "abc-def-ghi", "k"} {
		if !slices.Contains(got, want) {
			t.Errorf("Secrets = %v, lacks %q", got, want)
		}
	}
}

// An empty pool is named where a person reads it: the CI requires the secret,
// masks each link and its slug, and hands it to every gate step.
func TestCIRequiresAndMasksTheDionPool(t *testing.T) {
	b, err := os.ReadFile(filepath.Join("..", "..", ".github", "workflows", "ci.yml"))
	if err != nil {
		t.Fatal(err)
	}
	ci := string(b)
	for _, want := range []string{
		"require GATE_DION_ROOMS ",
		`done < <(entries "$GATE_DION_ROOMS")`,
		"provider: [jitsi, mtslink, dion, ktalk]",
	} {
		if !strings.Contains(ci, want) {
			t.Errorf("ci.yml lacks %q", want)
		}
	}
	if n := strings.Count(ci, "OLCRTC_GATE_DION_ROOMS: ${{ secrets.GATE_DION_ROOMS }}"); n != 3 {
		t.Errorf("ci.yml hands the dion pool to %d gate steps, want 3", n)
	}
}
