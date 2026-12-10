package dnspool

import (
	"context"
	"net"
	"path/filepath"
	"testing"
	"time"

	mDNS "github.com/miekg/dns"
)

func TestExpandWithAutoAndCountryAndCIDR(t *testing.T) {
	candidates := ExpandWith([]string{"192.168.1.0/30", "dot://1.1.1.1:853", "auto"}, DiscoveryOptions{Country: "ru"})
	if len(candidates) < 200 {
		t.Fatalf("expected large bundled catalog expansion, got %d", len(candidates))
	}
	// First entries preserve user order before auto candidates.
	wantHead := []string{
		"192.168.1.0:53", "192.168.1.1:53", "192.168.1.2:53", "192.168.1.3:53",
		"dot://1.1.1.1:853",
	}
	for i, w := range wantHead {
		if candidates[i].Address != w {
			t.Fatalf("candidate[%d] = %q, want %q", i, candidates[i].Address, w)
		}
		if candidates[i].Auto {
			t.Fatalf("candidate[%d] %q should not be marked Auto", i, w)
		}
	}
	foundSeed := false
	for _, c := range candidates {
		if c.Address == "8.8.8.8:53" && c.Auto && c.Tier == TierDiscovery {
			foundSeed = true
			break
		}
	}
	if !foundSeed {
		t.Fatal("expected discovery seed 8.8.8.8:53 in expanded list")
	}
}

func TestHistorySortAndPersistence(t *testing.T) {
	path := filepath.Join(t.TempDir(), "history.json")
	h := LoadHistory(path)
	h.Record("8.8.8.8:53", 3)
	h.Record("9.9.9.9:53", -3)
	// A subsequent success forgets prior failures and lifts score to at least 1.
	if s := h.Record("9.9.9.9:53", 1); s != 1 {
		t.Fatalf("score after recovery = %d, want 1", s)
	}
	if err := h.Save(); err != nil {
		t.Fatalf("Save: %v", err)
	}

	reloaded := LoadHistory(path)
	if reloaded.Score("8.8.8.8:53") != 3 {
		t.Fatalf("reloaded score = %d, want 3", reloaded.Score("8.8.8.8:53"))
	}

	cands := []Candidate{
		{Address: "1.1.1.1:53", Auto: true, Tier: TierBuiltin},
		{Address: "9.9.9.9:53", Auto: true, Tier: TierDiscovery},
		{Address: "8.8.8.8:53", Auto: true, Tier: TierBuiltin},
	}
	reloaded.Sort(cands)
	if cands[0].Address != "8.8.8.8:53" || cands[1].Address != "9.9.9.9:53" {
		t.Fatalf("unexpected sort order: %+v", cands)
	}
}

func TestPoolFillAndRelayWithLocalMockDNS(t *testing.T) {
	// Spin up an ephemeral local UDP DNS responder so Fill + local relay work end-to-end offline.
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("ListenPacket: %v", err)
	}
	defer pc.Close()

	srv := &mDNS.Server{
		PacketConn: pc,
		Handler: mDNS.HandlerFunc(func(w mDNS.ResponseWriter, r *mDNS.Msg) {
			resp := new(mDNS.Msg)
			resp.SetReply(r)
			if len(r.Question) > 0 {
				q := r.Question[0]
				rr, err := mDNS.NewRR(q.Name + " 60 IN A 1.2.3.4")
				if err == nil {
					resp.Answer = append(resp.Answer, rr)
				}
			}
			_ = w.WriteMsg(resp)
		}),
	}
	go func() { _ = srv.ActivateAndServe() }()
	defer func() { _ = srv.Shutdown() }()

	pool, err := StartPool(nil, PoolOptions{LoadBalance: "auto", Duplicate: 1}, nil)
	if err != nil {
		t.Fatalf("StartPool: %v", err)
	}
	defer pool.Close()

	mockAddr := pc.LocalAddr().String()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	firstReady := make(chan struct{})
	go pool.Fill(ctx, FillOptions{
		Candidates: []Candidate{
			{Address: "127.0.0.1:1"}, // unreachable port -> fails
			{Address: mockAddr},
		},
		Want: 1,
		Probe: func(pCtx context.Context, addr string) error {
			msg, err := Probe(pCtx, addr, "www.google.com", mDNS.TypeA)
			return CheckAnswer(addr, msg, err)
		},
		OnFirst: func() {
			close(firstReady)
		},
	})

	select {
	case <-firstReady:
	case <-ctx.Done():
		t.Fatal("timed out waiting for pool OnFirst")
	}

	// Query the pool's local listener to verify the relay forwards to the winning upstream.
	resp, err := Probe(ctx, pool.Addr(), "example.com", mDNS.TypeA)
	if err := CheckAnswer(pool.Addr(), resp, err); err != nil {
		t.Fatalf("pool local query failed: %v", err)
	}
}

func TestFillStrictWantCapAndWavePriority(t *testing.T) {
	pool, err := StartPool(nil, PoolOptions{LoadBalance: "auto", Duplicate: 1}, nil)
	if err != nil {
		t.Fatalf("StartPool: %v", err)
	}
	defer pool.Close()

	historyPath := filepath.Join(t.TempDir(), "history.json")
	history := LoadHistory(historyPath)
	cands := []Candidate{
		{Address: "127.0.0.1:10001", Auto: true, Tier: TierDiscovery},
		{Address: "127.0.0.1:10002", Auto: true, Tier: TierDiscovery},
		{Address: "127.0.0.1:10003", Auto: true, Tier: TierDiscovery},
		{Address: "127.0.0.1:10004", Auto: true, Tier: TierDiscovery},
		{Address: "127.0.0.1:20001", Auto: true, Tier: TierBuiltin},
		{Address: "127.0.0.1:20002", Auto: true, Tier: TierBuiltin},
	}

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	builtinTouched := false
	added := pool.Fill(ctx, FillOptions{
		Candidates:  cands,
		Want:        2,
		Concurrency: 6,
		History:     history,
		Probe: func(_ context.Context, addr string) error {
			if addr >= "127.0.0.1:20000" {
				builtinTouched = true
			}
			time.Sleep(15 * time.Millisecond)
			return nil
		},
		OnFirst: func() { cancel() },
	})
	if added > 2 || pool.Working() > 2 {
		t.Fatalf("expected strict cap <= 2, got added=%d working=%d", added, pool.Working())
	}
	if builtinTouched {
		t.Fatal("TierBuiltin should not be probed when TierDiscovery satisfies Want")
	}
}

