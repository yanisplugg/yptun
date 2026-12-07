package browserprofile

import (
	"reflect"
	"strings"
	"testing"

	fhttp "github.com/bogdanfinn/fhttp"
	"github.com/bogdanfinn/tls-client/profiles"
)

func TestPlatformFromString(t *testing.T) {
	cases := []struct {
		in   string
		want Platform
	}{
		{"mobile", Mobile},
		{"desktop", Desktop},
		{"", Desktop},
		{"unknown", Desktop},
	}
	for _, tc := range cases {
		if got := PlatformFromString(tc.in); got != tc.want {
			t.Fatalf("PlatformFromString(%q) = %q, want %q", tc.in, got, tc.want)
		}
	}
}

func TestForIsDeterministicAndConsistent(t *testing.T) {
	for _, plat := range []Platform{Desktop, Mobile} {
		a, b := For(plat, "seed-1"), For(plat, "seed-1")
		if !reflect.DeepEqual(a, b) {
			t.Fatalf("%s: For not deterministic", plat)
		}
		if a.Platform != plat {
			t.Fatalf("Platform = %q, want %q", a.Platform, plat)
		}
		if !strings.Contains(a.UserAgent, "Chrome/146.0.0.0") {
			t.Fatalf("%s UA not chrome 146: %q", plat, a.UserAgent)
		}
		wantMobile := "?0"
		if plat == Mobile {
			wantMobile = "?1"
		}
		if a.SecChUaMobile != wantMobile {
			t.Fatalf("%s sec-ch-ua-mobile = %q, want %q", plat, a.SecChUaMobile, wantMobile)
		}
	}
}

func TestApplyFhttpDefaultAndCustomUA(t *testing.T) {
	p := For(Desktop, "seed-1")

	req, err := fhttp.NewRequest(fhttp.MethodPost, "https://example.com/", nil)
	if err != nil {
		t.Fatal(err)
	}
	ApplyFhttp(req, p, "")
	if req.Header.Get("User-Agent") != p.UserAgent {
		t.Fatalf("User-Agent = %q, want %q", req.Header.Get("User-Agent"), p.UserAgent)
	}
	if req.Header.Get("sec-ch-ua") != p.SecChUa {
		t.Fatalf("sec-ch-ua = %q, want %q", req.Header.Get("sec-ch-ua"), p.SecChUa)
	}
	if len(req.Header[fhttp.HeaderOrderKey]) == 0 {
		t.Fatal("header order not set")
	}

	reqCustom, err := fhttp.NewRequest(fhttp.MethodPost, "https://example.com/", nil)
	if err != nil {
		t.Fatal(err)
	}
	const customUA = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15"
	ApplyFhttp(reqCustom, p, customUA)
	if reqCustom.Header.Get("User-Agent") != customUA {
		t.Fatalf("User-Agent = %q, want %q", reqCustom.Header.Get("User-Agent"), customUA)
	}
	if got := reqCustom.Header.Get("sec-ch-ua"); got != "" {
		t.Fatalf("custom UA must not send mismatched sec-ch-ua, got %q", got)
	}
}

func TestClientProfileIsChrome146(t *testing.T) {
	for _, plat := range []Platform{Desktop, Mobile} {
		got := For(plat, "seed").ClientProfile()
		if got.GetClientHelloStr() != profiles.Chrome_146.GetClientHelloStr() {
			t.Fatalf("For(%s).ClientProfile() = %s", plat, got.GetClientHelloStr())
		}
	}
}
