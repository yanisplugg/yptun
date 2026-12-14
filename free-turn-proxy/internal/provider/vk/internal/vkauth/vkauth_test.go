package vkauth

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	fhttp "github.com/bogdanfinn/fhttp"
	"github.com/samosvalishe/free-turn-proxy/internal/provider"
)

// stdHTTPDoer адаптирует net/http.Client под httpDoer для тестов с httptest.Server.
type stdHTTPDoer struct {
	client *http.Client
}

func (d *stdHTTPDoer) Do(req *fhttp.Request) (*fhttp.Response, error) {
	stdReq, err := http.NewRequestWithContext(req.Context(), req.Method, req.URL.String(), req.Body)
	if err != nil {
		return nil, err
	}
	for k, vals := range req.Header {
		if k == fhttp.HeaderOrderKey || k == fhttp.PHeaderOrderKey {
			continue
		}
		for _, v := range vals {
			stdReq.Header.Add(k, v)
		}
	}
	resp, err := d.client.Do(stdReq) //nolint:bodyclose // тело закрывается в вызывающем postForm
	if err != nil {
		return nil, err
	}
	fh := make(fhttp.Header, len(resp.Header))
	for k, vals := range resp.Header {
		fh[k] = append([]string(nil), vals...)
	}
	return &fhttp.Response{
		Status:     resp.Status,
		StatusCode: resp.StatusCode,
		Header:     fh,
		Body:       resp.Body,
	}, nil
}

func (d *stdHTTPDoer) CloseIdleConnections() { d.client.CloseIdleConnections() }

func newTestAccount(t *testing.T, srv *httptest.Server, cfg AccountConfig) *Account {
	t.Helper()
	a := NewAccount(cfg)
	a.minInterval = 0
	a.ep = endpoints{
		webToken:        srv.URL + "/web_token",
		execute:         srv.URL + "/execute",
		okCalls:         srv.URL + "/fb.do",
		checkCookieHost: func(string) bool { return true },
	}
	a.newClient = func() (httpDoer, error) {
		return &stdHTTPDoer{client: srv.Client()}, nil
	}
	return a
}

func TestParseSessionInput(t *testing.T) {
	s, err := ParseSessionInput("Cookie: remixsid=abc; remixnsid=xyz")
	if err != nil {
		t.Fatalf("ParseSessionInput(raw) err = %v", err)
	}
	if s.Cookies != "remixsid=abc; remixnsid=xyz" {
		t.Fatalf("Cookies = %q", s.Cookies)
	}

	s, err = ParseSessionInput(`{"cookies":"a=1; b=2","ua":"TestUA/1.0"}`)
	if err != nil {
		t.Fatalf("ParseSessionInput(json) err = %v", err)
	}
	if s.Cookies != "a=1; b=2" || s.UserAgent != "TestUA/1.0" {
		t.Fatalf("parsed json = %+v", s)
	}

	for _, bad := range []string{"", "   ", "not-a-cookie", "{}", `{"cookies":""}`, "a=1\r\nEvil: yes"} {
		if _, perr := ParseSessionInput(bad); !errors.Is(perr, ErrInvalidCookies) {
			t.Errorf("ParseSessionInput(%q) err = %v, want ErrInvalidCookies", bad, perr)
		}
	}

	s, err = ParseSessionInput(`{"cookies":"a=1","ua":"Bad\r\nInject: 1"}`)
	if err != nil {
		t.Fatalf("ParseSessionInput(bad ua) err = %v", err)
	}
	if s.UserAgent != "" {
		t.Fatalf("UserAgent with CRLF kept: %q", s.UserAgent)
	}
}

func TestFilterCookiesForHost(t *testing.T) {
	now := time.Unix(1700000000, 0)
	s := newCookieStore("remixsid=old")

	raw := []*fhttp.Cookie{
		{Name: "remixsid", Value: "new", Domain: ".vk.ru", Path: "/"},
		// Legacy DELETED для другого домена или другого пути не должен стирать свежую куку.
		{Name: "remixsid", Value: "DELETED", Domain: ".vk.com", Path: "/"},
		{Name: "remixsid", Value: "DELETED", Domain: "login.vk.ru", Path: "/other"},
		{Name: "other", Value: "x", Domain: "api.vk.ru", Path: "/"},
		{Name: "hostonly", Value: "ok"},
	}
	filtered := filterCookiesForHost(raw, "login.vk.ru")
	if !s.merge(filtered, now) {
		t.Fatal("expected changed=true")
	}
	if got := s.header(); got != "remixsid=new; hostonly=ok" {
		t.Fatalf("header = %q, want %q", got, "remixsid=new; hostonly=ok")
	}
}

func TestCookieStoreMerge(t *testing.T) {
	now := time.Unix(1700000000, 0)
	s := newCookieStore("a=1; b=2; c=3; d=4")

	// Неизменные значения не должны выставлять changed.
	if s.merge([]*fhttp.Cookie{{Name: "a", Value: "1"}}, now) {
		t.Fatal("unchanged cookie reported changed")
	}

	changed := s.merge([]*fhttp.Cookie{
		{Name: "a", Value: "10"},
		{Name: "b", Value: "x", MaxAge: -1},
		{Name: "c", Value: "x", Expires: now.Add(-time.Second)},
		{Name: "d", Value: "DELETED"},
		{Name: "e", Value: "5"},
	}, now)
	if !changed {
		t.Fatal("expected changed=true")
	}
	if got := s.header(); got != "a=10; e=5" {
		t.Fatalf("header = %q, want %q", got, "a=10; e=5")
	}
}

func TestSessionFilePersistence(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, SessionFile)
	paths := []string{path}

	want := SessionData{Cookies: "remixsid=secret1", UserAgent: "CustomUA"}
	if !SaveSession(paths, want) {
		t.Fatal("SaveSession returned false")
	}
	got, ok := LoadSession(paths)
	if !ok || got != want {
		t.Fatalf("LoadSession = (%+v, %v), want (%+v, true)", got, ok, want)
	}

	rawPath := filepath.Join(dir, "raw.txt")
	if err := os.WriteFile(rawPath, []byte("Cookie: remixsid=fromtxt; k=v\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	gotRaw, err := LoadSessionFile(rawPath)
	if err != nil || gotRaw.Cookies != "remixsid=fromtxt; k=v" {
		t.Fatalf("LoadSessionFile(raw) = (%+v, %v)", gotRaw, err)
	}

	if err := ClearSession(paths); err != nil {
		t.Fatalf("ClearSession err = %v", err)
	}
	if _, ok := LoadSession(paths); ok {
		t.Fatal("LoadSession still found cleared session")
	}
}

func TestParseTurnExpiry(t *testing.T) {
	now := time.Unix(1700000000, 0)

	future := fmt.Sprintf("%d:601279409979", now.Add(2*time.Hour).Unix())
	got := parseTurnExpiry(future, now)
	if want := now.Add(2*time.Hour - CacheSafetyMargin); !got.Equal(want) {
		t.Fatalf("future = %v, want %v", got, want)
	}

	past := fmt.Sprintf("%d:1", now.Add(-time.Hour).Unix())
	if got := parseTurnExpiry(past, now); !got.Equal(now.Add(MinCredentialTTL)) {
		t.Fatalf("past = %v, want +1m", got)
	}

	if got := parseTurnExpiry("badformat", now); !got.Equal(now.Add(CredentialLifetime - CacheSafetyMargin)) {
		t.Fatalf("fallback = %v", got)
	}
}

func TestOrderAddrs(t *testing.T) {
	addrs := []string{"a:1", "b:2", "c:3"}
	if got := OrderAddrs(addrs, 1); !reflect.DeepEqual(got, []string{"b:2", "c:3", "a:1"}) {
		t.Fatalf("OrderAddrs(1) = %v", got)
	}
	if got := OrderAddrs(addrs, 0); !reflect.DeepEqual(got, []string{"a:1", "b:2", "c:3"}) {
		t.Fatalf("OrderAddrs(0) = %v", got)
	}
}

func TestJoinCallFullChainAndCookieIsolation(t *testing.T) {
	var webTokenCalls, executeCalls, loginCalls, joinCalls atomic.Int32
	futureUser := fmt.Sprintf("%d:12345", time.Now().Add(2*time.Hour).Unix())
	const customUA = "CustomWebView/99.0"

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		if r.Header.Get("User-Agent") != customUA {
			t.Errorf("%s User-Agent = %q, want %q", r.URL.Path, r.Header.Get("User-Agent"), customUA)
		}
		if r.Header.Get("sec-ch-ua") != "" {
			t.Errorf("%s unexpected sec-ch-ua with custom UA: %q", r.URL.Path, r.Header.Get("sec-ch-ua"))
		}
		switch r.URL.Path {
		case "/web_token":
			webTokenCalls.Add(1)
			if r.Header.Get("Cookie") != "remixsid=initial" {
				t.Errorf("web_token Cookie = %q", r.Header.Get("Cookie"))
			}
			http.SetCookie(w, &http.Cookie{
				Name:     "remixsid",
				Value:    "rotated",
				Secure:   true,
				HttpOnly: true,
				SameSite: http.SameSiteLaxMode,
			})
			_, _ = w.Write([]byte(`{"type":"okay","data":{"access_token":"wtok-1"}}`))
		case "/execute":
			executeCalls.Add(1)
			if c := r.Header.Get("Cookie"); c != "" {
				t.Errorf("execute leaked Cookie header: %q", c)
			}
			if !strings.Contains(string(body), "access_token=wtok-1") {
				t.Errorf("execute body missing token: %s", body)
			}
			_, _ = w.Write([]byte(`{"response":{"token":"okauth-1"}}`))
		case "/fb.do":
			if c := r.Header.Get("Cookie"); c != "" {
				t.Errorf("fb.do leaked Cookie header: %q", c)
			}
			if strings.Contains(string(body), "method=auth.anonymLogin") {
				loginCalls.Add(1)
				if !strings.Contains(string(body), "okauth-1") {
					t.Errorf("anonymLogin body missing auth_token: %s", body)
				}
				_, _ = w.Write([]byte(`{"session_key":"sk-1"}`))
				return
			}
			if strings.Contains(string(body), "method=vchat.joinConversationByLink") {
				joinCalls.Add(1)
				if !strings.Contains(string(body), "session_key=sk-1") {
					t.Errorf("vchat body missing session_key: %s", body)
				}
				resp := map[string]any{
					"turn_server": map[string]any{
						"username":   futureUser,
						"credential": "pass-1",
						"urls":       []string{"turn:1.2.3.4:3478?transport=tcp", "turns:5.6.7.8:443?transport=tcp"},
					},
				}
				_ = json.NewEncoder(w).Encode(resp)
				return
			}
			t.Errorf("unexpected fb.do body: %s", body)
		default:
			t.Errorf("unexpected path %s", r.URL.Path)
		}
	}))
	defer srv.Close()

	sessionPath := filepath.Join(t.TempDir(), SessionFile)
	var rotatedGot string
	acc := newTestAccount(t, srv, AccountConfig{
		StatePaths: []string{sessionPath},
		Initial:    SessionData{Cookies: "remixsid=initial", UserAgent: customUA},
		OnCookiesUpdated: func(c string) {
			rotatedGot = c
		},
	})

	creds1, err := acc.JoinCall(context.Background(), "LINK_A", 1)
	if err != nil {
		t.Fatalf("JoinCall(LINK_A) err = %v", err)
	}
	if creds1.Username != futureUser || creds1.Password != "pass-1" ||
		!reflect.DeepEqual(creds1.ServerAddrs, []string{"1.2.3.4:3478", "5.6.7.8:443"}) {
		t.Fatalf("creds1 = %+v", creds1)
	}
	if rotatedGot != "remixsid=rotated" || acc.Cookies() != "remixsid=rotated" {
		t.Fatalf("rotated cookies = (%q, %q)", rotatedGot, acc.Cookies())
	}
	persisted, ok := LoadSession([]string{sessionPath})
	if !ok || persisted.Cookies != "remixsid=rotated" || persisted.UserAgent != customUA {
		t.Fatalf("persisted = (%+v, %v)", persisted, ok)
	}

	// Второй звонок (другая ссылка) должен переиспользовать web_token + okAuthToken + okSessionKey.
	if _, err := acc.JoinCall(context.Background(), "LINK_B", 2); err != nil {
		t.Fatalf("JoinCall(LINK_B) err = %v", err)
	}
	if webTokenCalls.Load() != 1 || executeCalls.Load() != 1 || loginCalls.Load() != 1 || joinCalls.Load() != 2 {
		t.Fatalf("calls = web:%d exec:%d login:%d join:%d, want 1/1/1/2",
			webTokenCalls.Load(), executeCalls.Load(), loginCalls.Load(), joinCalls.Load())
	}
}

func TestJoinCallCascadeRefresh(t *testing.T) {
	var webVer, execVer, loginVer atomic.Int32
	var forceJoinStale, forceLoginStale, forceExecStale atomic.Bool

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		switch r.URL.Path {
		case "/web_token":
			v := webVer.Add(1)
			_, _ = fmt.Fprintf(w, `{"type":"okay","data":{"access_token":"wt-%d"}}`, v)
		case "/execute":
			if forceExecStale.Swap(false) {
				_, _ = w.Write([]byte(`{"error":{"error_code":5,"error_msg":"invalid token"}}`))
				return
			}
			v := execVer.Add(1)
			_, _ = fmt.Fprintf(w, `{"response":{"token":"oa-%d"}}`, v)
		case "/fb.do":
			if strings.Contains(string(body), "method=auth.anonymLogin") {
				if forceLoginStale.Swap(false) {
					_, _ = w.Write([]byte(`{"error_code":100,"error_msg":"bad auth_token"}`))
					return
				}
				v := loginVer.Add(1)
				_, _ = fmt.Fprintf(w, `{"session_key":"sk-%d"}`, v)
				return
			}
			if forceJoinStale.Swap(false) {
				_, _ = w.Write([]byte(`{"error_code":102,"error_msg":"PARAM_SESSION_EXPIRED"}`))
				return
			}
			_, _ = w.Write([]byte(`{"turn_server":{"username":"u","credential":"p","urls":["turn:1.1.1.1:3478"]}}`))
		}
	}))
	defer srv.Close()

	acc := newTestAccount(t, srv, AccountConfig{Initial: SessionData{Cookies: "remixsid=ok"}})
	if _, err := acc.JoinCall(context.Background(), "L1", 1); err != nil {
		t.Fatalf("initial JoinCall err = %v", err)
	}

	// Каскад: vchat stale -> login stale -> execute stale -> полный рефреш от web_token.
	forceJoinStale.Store(true)
	forceLoginStale.Store(true)
	forceExecStale.Store(true)

	if _, err := acc.JoinCall(context.Background(), "L1", 1); err != nil {
		t.Fatalf("cascade refresh JoinCall err = %v", err)
	}
	if webVer.Load() != 2 || execVer.Load() != 2 || loginVer.Load() != 2 {
		t.Fatalf("versions = web:%d exec:%d login:%d, want 2/2/2", webVer.Load(), execVer.Load(), loginVer.Load())
	}
}

func TestJoinCallTerminalErrors(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		switch r.URL.Path {
		case "/web_token":
			_, _ = w.Write([]byte(`{"type":"okay","data":{"access_token":"wt"}}`))
		case "/execute":
			_, _ = w.Write([]byte(`{"response":{"token":"oa"}}`))
		case "/fb.do":
			if strings.Contains(string(body), "method=auth.anonymLogin") {
				_, _ = w.Write([]byte(`{"session_key":"sk"}`))
				return
			}
			if strings.Contains(string(body), "joinLink=BAD") {
				_, _ = w.Write([]byte(`{"error_code":900,"error_msg":"CONVERSATION_NOT_FOUND"}`))
				return
			}
			_, _ = w.Write([]byte(`{"error_code":901,"error_msg":"PARTICIPANTS_LIMIT"}`))
		}
	}))
	defer srv.Close()

	acc := newTestAccount(t, srv, AccountConfig{Initial: SessionData{Cookies: "remixsid=ok"}})
	if _, err := acc.JoinCall(context.Background(), "BAD", 1); !errors.Is(err, ErrInvalidJoinLink) || !errors.Is(err, provider.ErrFatalNoStreams) {
		t.Fatalf("BAD link err = %v, want ErrInvalidJoinLink", err)
	}
	if _, err := acc.JoinCall(context.Background(), "FULL", 1); !errors.Is(err, ErrCallFull) {
		t.Fatalf("FULL link err = %v, want ErrCallFull", err)
	}
}

func TestWaitForAuthFlowAndCancel(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		switch r.URL.Path {
		case "/web_token":
			if r.Header.Get("Cookie") != "remixsid=fresh" {
				_, _ = w.Write([]byte(`{"type":"error","error_info":"expired"}`))
				return
			}
			_, _ = w.Write([]byte(`{"type":"okay","data":{"access_token":"wt-fresh"}}`))
		case "/execute":
			_, _ = w.Write([]byte(`{"response":{"token":"oa-fresh"}}`))
		case "/fb.do":
			if strings.Contains(string(body), "method=auth.anonymLogin") {
				_, _ = w.Write([]byte(`{"session_key":"sk-fresh"}`))
				return
			}
			_, _ = w.Write([]byte(`{"turn_server":{"username":"u","credential":"p","urls":["turn:9.9.9.9:3478"]}}`))
		}
	}))
	defer srv.Close()

	// Без WaitForAuth - немедленная терминальная ошибка.
	noWait := newTestAccount(t, srv, AccountConfig{Initial: SessionData{Cookies: "remixsid=stale"}})
	if _, err := noWait.JoinCall(context.Background(), "L1", 1); !errors.Is(err, ErrSessionExpired) {
		t.Fatalf("noWait err = %v, want ErrSessionExpired", err)
	}

	// С WaitForAuth: два параллельных потока должны вызвать OnAuthRequired один раз и оба получить креды.
	authReqCh := make(chan struct{}, 4)
	var authReqCount atomic.Int32
	acc := newTestAccount(t, srv, AccountConfig{
		Initial:     SessionData{Cookies: "remixsid=stale"},
		WaitForAuth: true,
		OnAuthRequired: func() {
			authReqCount.Add(1)
			authReqCh <- struct{}{}
		},
	})

	var wg sync.WaitGroup
	errs := make([]error, 2)
	for i := range 2 {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			_, errs[idx] = acc.JoinCall(context.Background(), "L1", idx+1)
		}(i)
	}

	select {
	case <-authReqCh:
	case <-time.After(2 * time.Second):
		t.Fatal("OnAuthRequired not called")
	}
	if !acc.AuthPending() {
		t.Fatal("AuthPending = false while waiting")
	}
	if err := acc.SetSession("remixsid=fresh", ""); err != nil {
		t.Fatalf("SetSession err = %v", err)
	}
	wg.Wait()
	for i, err := range errs {
		if err != nil {
			t.Fatalf("worker %d err = %v", i, err)
		}
	}
	if authReqCount.Load() != 1 {
		t.Fatalf("OnAuthRequired called %d times, want 1", authReqCount.Load())
	}

	// CancelAuth прерывает ожидание с ErrAuthCancelled.
	_ = acc.ClearSession()
	errCh := make(chan error, 1)
	go func() {
		_, err := acc.JoinCall(context.Background(), "L1", 1)
		errCh <- err
	}()
	select {
	case <-authReqCh:
	case <-time.After(2 * time.Second):
		t.Fatal("OnAuthRequired not called after ClearSession")
	}
	acc.CancelAuth()
	if err := <-errCh; !errors.Is(err, ErrAuthCancelled) {
		t.Fatalf("after CancelAuth err = %v, want ErrAuthCancelled", err)
	}
}

func TestParallelWaitAuthCancelAndContextDone(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		t.Error("unexpected HTTP request while cookies are empty")
		w.WriteHeader(http.StatusInternalServerError)
	}))
	defer srv.Close()

	// CancelAuth при нескольких параллельных потоках: OnAuthRequired вызывается ровно 1 раз.
	var reqCount atomic.Int32
	reqCh := make(chan struct{}, 4)
	acc := newTestAccount(t, srv, AccountConfig{
		WaitForAuth: true,
		OnAuthRequired: func() {
			reqCount.Add(1)
			reqCh <- struct{}{}
		},
	})

	var wg sync.WaitGroup
	errs := make([]error, 3)
	for i := range 3 {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			_, errs[idx] = acc.JoinCall(context.Background(), "L1", idx+1)
		}(i)
	}
	<-reqCh
	// Даём остальным горутинам встать на fetchMu до CancelAuth.
	time.Sleep(20 * time.Millisecond)
	acc.CancelAuth()
	wg.Wait()

	if reqCount.Load() != 1 {
		t.Fatalf("CancelAuth: OnAuthRequired called %d times, want 1", reqCount.Load())
	}
	for i, err := range errs {
		if !errors.Is(err, ErrAuthCancelled) {
			t.Fatalf("CancelAuth worker %d err = %v, want ErrAuthCancelled", i, err)
		}
	}

	// Отмена ctx при нескольких параллельных потоках: OnAuthRequired также вызывается ровно 1 раз.
	reqCount.Store(0)
	_ = acc.ClearSession()
	ctx, cancel := context.WithCancel(context.Background())
	for i := range 3 {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			_, errs[idx] = acc.JoinCall(ctx, "L1", idx+1)
		}(i)
	}
	<-reqCh
	time.Sleep(20 * time.Millisecond)
	cancel()
	wg.Wait()

	if reqCount.Load() != 1 {
		t.Fatalf("ctx cancel: OnAuthRequired called %d times, want 1", reqCount.Load())
	}
	for i, err := range errs {
		if !errors.Is(err, context.Canceled) {
			t.Fatalf("ctx cancel worker %d err = %v, want context.Canceled", i, err)
		}
	}
}

func TestMintWebTokenTOCTOUAndKeepStateOnExpire(t *testing.T) {
	startedStale := make(chan struct{}, 1)
	releaseStale := make(chan struct{})

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		switch r.URL.Path {
		case "/web_token":
			if r.Header.Get("Cookie") == "remixsid=stale" {
				startedStale <- struct{}{}
				<-releaseStale
				_, _ = w.Write([]byte(`{"type":"error","error_info":"expired"}`))
				return
			}
			if r.Header.Get("Cookie") == "remixsid=fresh" {
				_, _ = w.Write([]byte(`{"type":"okay","data":{"access_token":"wt-ok"}}`))
				return
			}
			_, _ = w.Write([]byte(`{"type":"error","error_info":"bad"}`))
		case "/execute":
			_, _ = w.Write([]byte(`{"response":{"token":"oa-ok"}}`))
		case "/fb.do":
			if strings.Contains(string(body), "method=auth.anonymLogin") {
				_, _ = w.Write([]byte(`{"session_key":"sk-ok"}`))
				return
			}
			_, _ = w.Write([]byte(`{"turn_server":{"username":"u","credential":"p","urls":["turn:1.1.1.1:3478"]}}`))
		}
	}))
	defer srv.Close()

	// SetSession во время запроса со старыми куками не должен стираться запоздалым ответом.
	var authCalls atomic.Int32
	acc := newTestAccount(t, srv, AccountConfig{
		Initial:     SessionData{Cookies: "remixsid=stale"},
		WaitForAuth: true,
		OnAuthRequired: func() {
			authCalls.Add(1)
		},
	})
	done := make(chan error, 1)
	go func() {
		_, err := acc.JoinCall(context.Background(), "L1", 1)
		done <- err
	}()
	<-startedStale
	if err := acc.SetSession("remixsid=fresh", ""); err != nil {
		t.Fatal(err)
	}
	close(releaseStale)
	if err := <-done; err != nil {
		t.Fatalf("JoinCall with concurrent SetSession err = %v", err)
	}
	if authCalls.Load() != 0 {
		t.Fatalf("OnAuthRequired called %d times, want 0", authCalls.Load())
	}
	if acc.Cookies() != "remixsid=fresh" {
		t.Fatalf("Cookies = %q, want remixsid=fresh", acc.Cookies())
	}

	// KeepStateOnExpire сохраняет пользовательский файл -vk-cookies-file на диске.
	filePath := filepath.Join(t.TempDir(), "user_cookies.txt")
	if err := os.WriteFile(filePath, []byte("remixsid=bad"), 0o600); err != nil {
		t.Fatal(err)
	}
	var invalidated atomic.Bool
	keepAcc := newTestAccount(t, srv, AccountConfig{
		StatePaths:        []string{filePath},
		KeepStateOnExpire: true,
		Initial:           SessionData{Cookies: "remixsid=bad"},
		OnSessionInvalidated: func() {
			invalidated.Store(true)
		},
	})
	if _, err := keepAcc.JoinCall(context.Background(), "L1", 1); !errors.Is(err, ErrSessionExpired) {
		t.Fatalf("keepAcc err = %v, want ErrSessionExpired", err)
	}
	if !invalidated.Load() {
		t.Fatal("OnSessionInvalidated was not called")
	}
	if _, err := os.Stat(filePath); err != nil {
		t.Fatalf("KeepStateOnExpire deleted user file: %v", err)
	}

	// Битые куки, поданные через SetSession после waitOrFailAuth, очищаются при повторном ErrSessionExpired.
	badSessionPath := filepath.Join(t.TempDir(), SessionFile)
	authReqCh := make(chan struct{}, 2)
	badAcc := newTestAccount(t, srv, AccountConfig{
		StatePaths:  []string{badSessionPath},
		Initial:     SessionData{Cookies: "remixsid=bad1"},
		WaitForAuth: true,
		OnAuthRequired: func() {
			authReqCh <- struct{}{}
		},
	})
	badDone := make(chan error, 1)
	go func() {
		_, err := badAcc.JoinCall(context.Background(), "L1", 1)
		badDone <- err
	}()
	<-authReqCh
	if err := badAcc.SetSession("remixsid=still_bad", ""); err != nil {
		t.Fatal(err)
	}
	if err := <-badDone; !errors.Is(err, ErrSessionExpired) {
		t.Fatalf("second invalid cookies err = %v, want ErrSessionExpired", err)
	}
	if badAcc.HasSession() {
		t.Fatal("HasSession() = true after second ErrSessionExpired")
	}
	if _, ok := LoadSession([]string{badSessionPath}); ok {
		t.Fatal("broken session remained persisted on disk")
	}
}

func TestClassifyErrorsAndRateLimits(t *testing.T) {
	if err := classifyOKJoinError(100, "PARAM : invalid session_key"); !errors.Is(err, errOKSessionStale) {
		t.Fatalf("invalid session_key err = %v, want errOKSessionStale", err)
	}
	if err := classifyOKJoinError(100, "rate limit exceeded"); !errors.Is(err, ErrVKRateLimit) {
		t.Fatalf("rate limit err = %v, want ErrVKRateLimit", err)
	}

	var mode atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch mode.Load() {
		case 1:
			w.WriteHeader(http.StatusTooManyRequests)
		case 2:
			if r.URL.Path == "/web_token" {
				_, _ = w.Write([]byte(`{"type":"okay","data":{"access_token":"wt"}}`))
				return
			}
			_, _ = w.Write([]byte(`{"error":{"error_code":6,"error_msg":"Too many requests per second"}}`))
		}
	}))
	defer srv.Close()

	mode.Store(1)
	acc429 := newTestAccount(t, srv, AccountConfig{Initial: SessionData{Cookies: "remixsid=ok"}})
	if _, err := acc429.JoinCall(context.Background(), "L1", 1); !errors.Is(err, ErrVKRateLimit) {
		t.Fatalf("HTTP 429 err = %v, want ErrVKRateLimit", err)
	}

	mode.Store(2)
	accCode6 := newTestAccount(t, srv, AccountConfig{Initial: SessionData{Cookies: "remixsid=ok"}})
	if _, err := accCode6.JoinCall(context.Background(), "L1", 1); !errors.Is(err, ErrVKRateLimit) {
		t.Fatalf("VK code 6 err = %v, want ErrVKRateLimit", err)
	}
}

func TestAutoCreateCallWhenLinkEmpty(t *testing.T) {
	var createdCalls atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = r.ParseForm()
		switch r.URL.Path {
		case "/web_token":
			_, _ = w.Write([]byte(`{"type":"okay","data":{"access_token":"wt1"}}`))
		case "/calls.start":
			createdCalls.Add(1)
			_, _ = w.Write([]byte(`{"response":{"join_link":"https://vk.ru/call/join/AUTO123"}}`))
		case "/execute":
			_, _ = w.Write([]byte(`{"response":{"token":"ok-tok"}}`))
		case "/fb.do":
			switch r.Form.Get("method") {
			case "auth.anonymLogin":
				_, _ = w.Write([]byte(`{"session_key":"sk1"}`))
			case "vchat.joinConversationByLink":
				if got := r.Form.Get("joinLink"); got != "AUTO123" {
					t.Errorf("joinLink = %q, want AUTO123", got)
				}
				_, _ = w.Write([]byte(`{"turn_server":{"username":"u","credential":"p","urls":["turn:1.2.3.4:3478?transport=udp"]}}`))
			}
		}
	}))
	defer srv.Close()

	acc := newTestAccount(t, srv, AccountConfig{Initial: SessionData{Cookies: "remixsid=ok"}})
	acc.ep.callsStart = srv.URL + "/calls.start"

	creds1, err := acc.JoinCall(context.Background(), "", 1)
	if err != nil {
		t.Fatalf("JoinCall 1 failed: %v", err)
	}
	if creds1.Link != "AUTO123" {
		t.Fatalf("creds1.Link = %q, want AUTO123", creds1.Link)
	}
	creds2, err := acc.JoinCall(context.Background(), "", 2)
	if err != nil {
		t.Fatalf("JoinCall 2 failed: %v", err)
	}
	if creds2.Link != "AUTO123" || createdCalls.Load() != 1 {
		t.Fatalf("expected 1 calls.start call and Link=AUTO123, got calls=%d link=%q", createdCalls.Load(), creds2.Link)
	}
}
