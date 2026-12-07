package dnspool

import (
	"context"
	"sync"
	"time"

	multidns "github.com/hiddify/hmrd_multi_resolver_dns"
)

const (
	DefaultFillWant        = 10
	DefaultFillConcurrency = 100
	DefaultFillRecheck     = 15 * time.Second
)

// FillOptions configure background resolver discovery and health replenishment.
type FillOptions struct {
	Candidates  []Candidate
	Probe       func(ctx context.Context, address string) error
	Want        int
	Concurrency int
	Pace        time.Duration
	Recheck     time.Duration
	History     *History
	OnFirst     func()
	Logger      multidns.Logger
}

// Working returns the number of registered resolvers in the pool that are not marked "down".
func (p *Pool) Working() int {
	_, working, _ := p.StatsSummary()
	return working
}

// Fill concurrently probes Candidates in order until Want working resolvers join the pool, saves
// history scores, and re-checks every Recheck interval to replenish resolvers that go down.
func (p *Pool) Fill(ctx context.Context, options FillOptions) int {
	if p == nil || options.Probe == nil {
		return 0
	}
	if options.Want <= 0 {
		options.Want = DefaultFillWant
	}
	if options.Concurrency <= 0 {
		options.Concurrency = DefaultFillConcurrency
	}
	if options.Recheck <= 0 {
		options.Recheck = DefaultFillRecheck
	}
	if options.History == nil {
		options.History = NewHistory()
	}
	history := options.History
	defer func() { _ = history.Save() }()

	var firstOnce sync.Once
	total := 0
	pending := options.Candidates
	for ctx.Err() == nil && len(pending) > 0 {
		need := options.Want - p.Working()
		if need > 0 {
			var added int
			added, pending = p.fillRound(ctx, options, pending, need, &firstOnce)
			total += added
			_ = history.Save()
			if len(pending) == 0 {
				break
			}
			if total > 0 && need-added > 0 && options.Logger != nil {
				options.Logger.Infof("smart_pool: %d of %d resolvers working", p.Working(), options.Want)
			}
		}
		select {
		case <-ctx.Done():
		case <-time.After(options.Recheck):
		}
	}
	return total
}

func (p *Pool) fillRound(
	ctx context.Context,
	options FillOptions,
	candidates []Candidate,
	need int,
	firstOnce *sync.Once,
) (int, []Candidate) {
	var (
		mu      sync.Mutex
		added   int
		skipped []Candidate
	)
	isFull := func() bool {
		mu.Lock()
		defer mu.Unlock()
		return added >= need
	}

	slots := make(chan struct{}, options.Concurrency)
	var wg sync.WaitGroup
	used := 0
	for _, candidate := range candidates {
		select {
		case slots <- struct{}{}:
		case <-ctx.Done():
		}
		if isFull() || ctx.Err() != nil {
			if ctx.Err() == nil {
				<-slots
			}
			break
		}
		used++
		if options.Pace > 0 && used > 1 {
			select {
			case <-time.After(options.Pace):
			case <-ctx.Done():
			}
		}
		cand := candidate
		wg.Go(func() {
			defer func() { <-slots }()
			if isFull() || ctx.Err() != nil {
				mu.Lock()
				skipped = append(skipped, cand)
				mu.Unlock()
				return
			}
			if err := options.Probe(ctx, cand.Address); err != nil {
				options.History.Record(cand.Address, -3)
				if options.Logger != nil {
					options.Logger.Debugf("smart_pool: resolver %s failed probe: %v", cand.Address, err)
				}
				return
			}
			if err := p.Add(cand.Address); err != nil {
				if options.Logger != nil {
					options.Logger.Warnf("smart_pool: resolver %s rejected: %v", cand.Address, err)
				}
				return
			}
			options.History.Record(cand.Address, 1)
			mu.Lock()
			added++
			mu.Unlock()
			if options.Logger != nil {
				options.Logger.Infof("smart_pool: resolver %s ready and added to pool", cand.Address)
			}
			firstOnce.Do(func() {
				_ = options.History.Save()
				if options.OnFirst != nil {
					options.OnFirst()
				}
			})
		})
	}
	wg.Wait()
	return added, append(skipped, candidates[used:]...)
}
