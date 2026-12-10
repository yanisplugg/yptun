package dnspool

import (
	"fmt"
	"strings"
	"time"

	multidns "github.com/hiddify/hmrd_multi_resolver_dns"
)

// PoolOptions tune a SmartPool instance. Zero values use multidns defaults (auto load balancing,
// adaptive timeout, rate limiting, hedging).
type PoolOptions struct {
	LoadBalance   string // auto, roundrobin, weighted, lowest_latency
	Deadline      time.Duration
	PerAttempt    time.Duration
	ProbeInterval time.Duration
	DownAfter     int
	Duplicate     int  // SpreadCount: number of resolvers sent to per query (copies included)
	FailFast      bool // true sets PacingMaxWait = -1 so rate-capped queries fail immediately instead of waiting
}

// Pool runs an isolated hmrd_multi_resolver_dns local UDP+TCP listener on 127.0.0.1 and spreads
// queries across validated healthy resolvers.
type Pool struct {
	manager *multidns.Manager
	addr    string
	dial    multidns.DialFunc
}

// StartPool binds a local DNS listener on a free 127.0.0.1 port and starts the pool manager.
func StartPool(log multidns.Logger, options PoolOptions, dial multidns.DialFunc) (*Pool, error) {
	var pacingWait time.Duration
	if options.FailFast {
		pacingWait = -1
	}
	mgrOpts := multidns.Options{
		DefaultDeadline:        options.Deadline,
		DefaultResolverTimeout: options.PerAttempt,
		ProbeInterval:          options.ProbeInterval,
		DownAfterFailures:      options.DownAfter,
		SpreadCount:            options.Duplicate,
		LoadBalance:            LBFromString(options.LoadBalance),
		PacingMaxWait:          pacingWait,
		Logger:                 log,
	}
	manager, addr, err := multidns.StartLocal(mgrOpts)
	if err != nil {
		return nil, fmt.Errorf("start smart resolver pool: %w", err)
	}
	return &Pool{
		manager: manager,
		addr:    addr,
		dial:    dial,
	}, nil
}

// Addr returns the local "127.0.0.1:port" the MasterDNS client queries as its upstream resolver.
func (p *Pool) Addr() string {
	if p == nil {
		return ""
	}
	return p.addr
}

// Add parses and registers a validated resolver in the pool.
func (p *Pool) Add(resolver string) error {
	cfg, err := multidns.ParseResolverURL(resolver)
	if err != nil {
		return err
	}
	cfg.Dialer = p.dial
	_, err = p.manager.AddResolver(cfg)
	return err
}

// StatsSummary reports (total, working, healthy) counts in the pool.
func (p *Pool) StatsSummary() (total, working, healthy int) {
	if p == nil || p.manager == nil {
		return 0, 0, 0
	}
	stats := p.manager.Stats()
	for _, s := range stats {
		total++
		if s.State != "down" {
			working++
		}
		if s.State == "healthy" {
			healthy++
		}
	}
	return total, working, healthy
}

// Close shuts down the local listener and underlying resolver manager.
func (p *Pool) Close() error {
	if p == nil || p.manager == nil {
		return nil
	}
	return p.manager.Close()
}

// LBFromString converts a config strategy string into a multidns.LBStrategy (defaulting to LBAuto).
func LBFromString(s string) multidns.LBStrategy {
	switch strings.ToLower(strings.TrimSpace(s)) {
	case "roundrobin", "round_robin", "round-robin":
		return multidns.LBRoundRobin
	case "weighted":
		return multidns.LBWeighted
	case "lowest_latency", "lowest-latency", "latency":
		return multidns.LBLowestLatency
	default:
		return multidns.LBAuto
	}
}
