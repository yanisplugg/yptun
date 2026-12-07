package dnspool

import (
	"encoding/json"
	"math/rand/v2"
	"os"
	"path/filepath"
	"sort"
	"sync"
)

// History stores persisted probe scores per resolver address so known-working resolvers are tried
// first on subsequent starts.
type History struct {
	mu           sync.Mutex
	path         string
	ResolverRate map[string]int `json:"resolver_rate"`
}

// NewHistory returns an empty in-memory history.
func NewHistory() *History {
	return &History{ResolverRate: make(map[string]int)}
}

// LoadHistory reads persisted resolver scores from path, returning an empty history if missing or
// unreadable.
func LoadHistory(path string) *History {
	h := &History{
		path:         path,
		ResolverRate: make(map[string]int),
	}
	if path == "" {
		return h
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		return h
	}
	var payload struct {
		ResolverRate map[string]int `json:"resolver_rate"`
	}
	if err := json.Unmarshal(raw, &payload); err != nil || payload.ResolverRate == nil {
		return h
	}
	h.ResolverRate = payload.ResolverRate
	return h
}

// Save writes the resolver scores to disk (no-op when created without a file path).
func (h *History) Save() error {
	if h == nil || h.path == "" {
		return nil
	}
	h.mu.Lock()
	snapshot := make(map[string]int, len(h.ResolverRate))
	for k, v := range h.ResolverRate {
		snapshot[k] = v
	}
	h.mu.Unlock()

	raw, err := json.Marshal(struct {
		ResolverRate map[string]int `json:"resolver_rate"`
	}{ResolverRate: snapshot})
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(h.path), 0o700); err != nil {
		return err
	}
	return os.WriteFile(h.path, raw, 0o600)
}

// Score returns a resolver's score, 0 when unknown.
func (h *History) Score(address string) int {
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.ResolverRate[address]
}

// Record updates a resolver's score by delta.
func (h *History) Record(address string, delta int) int {
	h.mu.Lock()
	defer h.mu.Unlock()
	next := addScore(h.ResolverRate[address], delta)
	h.ResolverRate[address] = next
	return next
}

// Sort orders candidates: shuffled within equal rank, then highest score first, explicit user entries
// prioritized over auto entries at equal score, and auto tiers sorted Discovery -> Country -> Builtin.
func (h *History) Sort(candidates []Candidate) {
	rand.Shuffle(len(candidates), func(i, j int) {
		candidates[i], candidates[j] = candidates[j], candidates[i]
	})
	h.mu.Lock()
	defer h.mu.Unlock()
	sort.SliceStable(candidates, func(i, j int) bool {
		a, b := candidates[i], candidates[j]
		sa, sb := h.ResolverRate[a.Address], h.ResolverRate[b.Address]
		if sa != sb {
			return sa > sb
		}
		if a.Auto != b.Auto {
			return !a.Auto
		}
		return a.Tier < b.Tier
	})
}
