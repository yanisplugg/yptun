package workspace

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"

	fhttp "github.com/bogdanfinn/fhttp"
	tlsclient "github.com/bogdanfinn/tls-client"
	"github.com/samosvalishe/free-turn-proxy/internal/captcha"
	"github.com/samosvalishe/free-turn-proxy/internal/captcha/browserprofile"
	"github.com/samosvalishe/free-turn-proxy/internal/logx"
)

// The network service and the browser PoW callback are controlled fixtures.
// SolveWithBrowserPow is the preserved production solver, including service verification.
func runPreservedSolver(t *testing.T, ctx context.Context, fields map[string]any) (string, error) {
	t.Helper()
	page, err := os.ReadFile("../../captcha/testdata/not_robot_captcha.html")
	if err != nil {
		t.Fatal(err)
	}
	var nonce int
	var hash string
	for {
		digest := sha256.Sum256([]byte("ST9BEClStK0wSdo4" + strconv.Itoa(nonce)))
		hash = hex.EncodeToString(digest[:])
		if strings.HasPrefix(hash, "00") {
			break
		}
		nonce++
	}
	raw, err := json.Marshal(map[string]any{
		"hash": hash, "nonce": nonce, "error": "", "duration_ms": 1, "telemetry": map[string]any{},
	})
	if err != nil {
		t.Fatal(err)
	}
	browserPow := "v2." + base64.StdEncoding.EncodeToString(raw)
	var verified atomic.Bool
	client := &solverFixtureClient{page: string(page)}
	client.do = func(r *fhttp.Request) (*fhttp.Response, error) {
		var response string
		switch {
		case r.Method == fhttp.MethodGet && strings.Contains(r.URL.Path, "captcha"):
			response = client.page
		case strings.HasSuffix(r.URL.Path, "captchaNotRobot.initSession"):
			response = `{"response":{"show_captcha_type":"checkbox"}}`
		case strings.HasSuffix(r.URL.Path, "captchaNotRobot.check"):
			body, _ := io.ReadAll(r.Body)
			values, _ := url.ParseQuery(string(body))
			if values.Get("session_token") != "fixture" || values.Get("hash") != browserPow {
				t.Error("solver did not forward the supplied challenge and browser proof")
				response = `{"response":{"status":"bot"}}`
			} else {
				verified.Store(true)
				response = `{"response":{"status":"ok","success_token":"service-confirmation"}}`
			}
		default:
			response = `{"response":{}}`
		}
		return &fhttp.Response{StatusCode: 200, Header: fhttp.Header{}, Body: io.NopCloser(strings.NewReader(response))}, nil
	}
	profile := browserprofile.For(browserprofile.Desktop, browserprofile.Identity{Seed: "fixture"})
	token, err := captcha.SolveWithBrowserPow(ctx, captcha.ParseError(fields), 1, client, profile, logx.Nop(), browserPow)
	if err == nil && !verified.Load() {
		t.Error("solver returned before service verification")
	}
	return token, err
}

type solverFixtureClient struct {
	tlsclient.HttpClient
	page string
	do   func(*fhttp.Request) (*fhttp.Response, error)
}

func (c *solverFixtureClient) Do(r *fhttp.Request) (*fhttp.Response, error) { return c.do(r) }
func (*solverFixtureClient) GetCookies(*url.URL) []*fhttp.Cookie            { return nil }
