package dnspool

import (
	_ "embed"
	"encoding/json"
	"fmt"
	"net"
	"net/netip"
	"strings"
	"sync"
	"time"

	multidns "github.com/hiddify/hmrd_multi_resolver_dns"
)

//go:embed resolvers_by_country.json
var builtinResolversJSON []byte

var (
	loadBuiltin = sync.OnceFunc(func() {
		countryResolvers = make(map[string][]string)
		_ = json.Unmarshal(builtinResolversJSON, &countryResolvers)
		normalized := make(map[string][]string, len(countryResolvers))
		resolverCountry = make(map[string]string)
		for country, resolvers := range countryResolvers {
			cc := strings.ToUpper(strings.TrimSpace(country))
			if cc == "" {
				continue
			}
			for _, resolver := range resolvers {
				ip := strings.TrimSpace(resolver)
				if ip == "" {
					continue
				}
				normalized[cc] = append(normalized[cc], ip)
				if _, exists := resolverCountry[ip]; !exists {
					resolverCountry[ip] = cc
				}
			}
		}
		countryResolvers = normalized
	})
	countryResolvers map[string][]string
	resolverCountry  map[string]string
)

// AutoResolver is the entry name requesting automatic resolver discovery from the bundled catalog.
const AutoResolver = "auto"

// Candidate tiers control initial priority among equal-score candidates.
const (
	TierDiscovery = iota // Reliable anycast / global seed resolvers
	TierCountry          // Bundled resolvers matching the requested country code
	TierBuiltin          // Remaining bundled resolvers across all countries
)

// Well-known reliable public / regional DNS resolvers tried before scanning the full global catalog.
var discoverySeeds = []string{
	"77.88.8.8:53",
	"77.88.8.1:53",
	"77.88.8.88:53",
	"195.208.4.1:53",
	"195.208.5.1:53",
	"193.58.251.251:53",
	"8.8.8.8:53",
	"8.8.4.4:53",
	"1.1.1.1:53",
	"1.0.0.1:53",
	"9.9.9.9:53",
	"149.112.112.112:53",
	"94.140.14.14:53",
	"94.140.15.15:53",
	"208.67.222.222:53",
	"208.67.220.220:53",
	"76.76.2.0:53",
	"4.2.2.1:53",
	"4.2.2.2:53",
}

// DiscoveryOptions tune resolver candidate expansion when "auto" is used.
type DiscoveryOptions struct {
	Country     string
	Want        int
	Concurrency int
	Pace        time.Duration
}

// Candidate is one resolver address eligible for probing and pool membership.
type Candidate struct {
	Address string
	Auto    bool
	Tier    int
}

// BuiltinResolvers returns all built-in public resolver IPs mapped to their country code.
func BuiltinResolvers() map[string]string {
	loadBuiltin()
	return resolverCountry
}

// BuiltinResolversByCountry returns built-in resolver IPs grouped by uppercase ISO country code.
func BuiltinResolversByCountry() map[string][]string {
	loadBuiltin()
	return countryResolvers
}

// Country returns the ISO country code of a built-in resolver IP, or "".
func Country(ip string) string {
	loadBuiltin()
	return resolverCountry[ip]
}

// HasAuto reports whether any resolver entry asks for automatic discovery.
func HasAuto(entries []string) bool {
	if len(entries) == 0 {
		return true
	}
	for _, entry := range entries {
		entry = strings.TrimSpace(entry)
		if entry == "" || strings.EqualFold(entry, AutoResolver) {
			return true
		}
	}
	return false
}

// NeedsSmartPool reports whether the resolver list contains "auto" or any scheme-based resolver
// (dot://, tls://, https://, doh://, tcp://, udp://) that the plain MasterDnsVPN client cannot handle alone.
func NeedsSmartPool(entries []string) bool {
	if HasAuto(entries) {
		return true
	}
	for _, entry := range entries {
		if strings.Contains(entry, "://") {
			return true
		}
	}
	return false
}

// Expand reads resolver entries using default discovery settings.
func Expand(entries []string) []Candidate {
	return ExpandWith(entries, DiscoveryOptions{})
}

// ExpandWith expands "auto"/empty entries into curated + country + global bundled candidates and
// keeps/expands manual entries (single hosts, URLs, or small IPv4 CIDRs up to /22).
func ExpandWith(entries []string, discovery DiscoveryOptions) []Candidate {
	loadBuiltin()
	var candidates []Candidate
	seen := make(map[string]struct{}, 256)
	add := func(addr string, auto bool, tier int) {
		addr = strings.TrimSpace(addr)
		if addr == "" {
			return
		}
		if _, dup := seen[addr]; dup {
			return
		}
		seen[addr] = struct{}{}
		candidates = append(candidates, Candidate{Address: addr, Auto: auto, Tier: tier})
	}

	autoAdded := false
	addAuto := func() {
		if autoAdded {
			return
		}
		autoAdded = true
		for _, addr := range discoverySeeds {
			add(addr, true, TierDiscovery)
		}
		if cc := strings.ToUpper(strings.TrimSpace(discovery.Country)); cc != "" {
			for _, ip := range countryResolvers[cc] {
				if net.ParseIP(ip) != nil {
					add(net.JoinHostPort(ip, "53"), true, TierCountry)
				}
			}
		}
		for ip := range resolverCountry {
			if net.ParseIP(ip) != nil {
				add(net.JoinHostPort(ip, "53"), true, TierBuiltin)
			}
		}
	}

	if len(entries) == 0 {
		addAuto()
		return candidates
	}

	for _, entry := range entries {
		entry = strings.TrimSpace(entry)
		if entry == "" || strings.EqualFold(entry, AutoResolver) {
			addAuto()
			continue
		}
		if !strings.Contains(entry, "://") && strings.Contains(entry, "/") {
			if expanded := expandCIDREntry(entry); len(expanded) > 0 {
				for _, addr := range expanded {
					add(addr, false, TierDiscovery)
				}
				continue
			}
		}
		add(entry, false, TierDiscovery)
	}
	return candidates
}

// expandCIDREntry expands an IPv4 CIDR (with optional :port, e.g. 192.168.1.0/30 or 10.0.0.0/28:5353)
// capped at /22 (1024 addresses) to keep memory bounded.
func expandCIDREntry(entry string) []string {
	cidrPart := entry
	port := "53"
	if idx := strings.LastIndex(entry, ":"); idx > strings.LastIndex(entry, "/") {
		cidrPart = entry[:idx]
		if p := strings.TrimSpace(entry[idx+1:]); p != "" {
			port = p
		}
	}
	prefix, err := netip.ParsePrefix(strings.TrimSpace(cidrPart))
	if err != nil || !prefix.Addr().Is4() || prefix.Bits() < 22 {
		return nil
	}
	prefix = prefix.Masked()
	var out []string
	for addr := prefix.Addr(); prefix.Contains(addr); addr = addr.Next() {
		out = append(out, net.JoinHostPort(addr.String(), port))
		if !addr.Next().IsValid() || len(out) >= 1024 {
			break
		}
	}
	return out
}

// ValidateResolver checks that a resolver string is accepted by multidns ("host", "host:port",
// "udp://", "tcp://", "dot://", "tls://", "https://", "doh://").
func ValidateResolver(address string) error {
	cfg, err := multidns.ParseResolverURL(address)
	if err != nil {
		return err
	}
	if cfg.Protocol == multidns.ProtoDoH {
		return nil
	}
	host, _, err := net.SplitHostPort(cfg.Address)
	if err != nil {
		return fmt.Errorf("resolver %q: %w", address, err)
	}
	if host == "" || strings.ContainsAny(host, "/ ") {
		return fmt.Errorf("resolver %q: invalid host", address)
	}
	return nil
}
