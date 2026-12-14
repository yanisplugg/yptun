package wdtt

import (
	"context"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
)

func TestFetchAccountVkSessionCredsAutoCreatesCall(t *testing.T) {
	var callsStartCount atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = r.ParseForm()
		switch r.URL.Path {
		case "/web_token":
			_, _ = w.Write([]byte(`{"type":"okay","data":{"access_token":"wt-1"}}`))
		case "/calls.start":
			callsStartCount.Add(1)
			_, _ = w.Write([]byte(`{"response":{"join_link":"https://vk.ru/call/join/WDTTAUTO1"}}`))
		case "/execute":
			_, _ = w.Write([]byte(`{"response":{"token":"ok-tok-1"}}`))
		case "/fb.do":
			switch r.Form.Get("method") {
			case "auth.anonymLogin":
				_, _ = w.Write([]byte(`{"session_key":"sk-1"}`))
			case "vchat.joinConversationByLink":
				if got := r.Form.Get("joinLink"); got != "WDTTAUTO1" {
					t.Errorf("joinLink = %q, want WDTTAUTO1", got)
				}
				_, _ = w.Write([]byte(`{"turn_server":{"username":"u1","credential":"p1","urls":["turn:1.2.3.4:3478?transport=udp"]}}`))
			}
		}
	}))
	defer srv.Close()

	origEp := vkAccountEp
	t.Cleanup(func() {
		vkAccountEp = origEp
		setVkAccountSession("", "")
		invalidateInjectedTurnCreds(accountAutoCallPlaceholder)
	})
	vkAccountEp = vkAccountEndpoints{
		webToken:   srv.URL + "/web_token",
		execute:    srv.URL + "/execute",
		callsStart: srv.URL + "/calls.start",
		okCalls:    srv.URL + "/fb.do",
	}
	setVkAccountSession("remixsid=test", "TestUA")
	invalidateInjectedTurnCreds(accountAutoCallPlaceholder)

	u, p, addrs, err := fetchAccountVkCreds(context.Background(), accountAutoCallPlaceholder, 1)
	if err != nil {
		t.Fatalf("fetchAccountVkCreds failed: %v", err)
	}
	if u != "u1" || p != "p1" || len(addrs) != 1 || addrs[0] != "1.2.3.4:3478" {
		t.Fatalf("unexpected creds: u=%q p=%q addrs=%v", u, p, addrs)
	}
	if callsStartCount.Load() != 1 {
		t.Fatalf("calls.start count = %d, want 1", callsStartCount.Load())
	}
}
