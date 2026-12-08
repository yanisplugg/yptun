package xraybridge

import (
	"encoding/json"
	"strings"

	"github.com/xtls/xray-core/common/geodata"
)

var ruleMatcherKeys = []string{
	"domain", "domains", "ip", "port", "sourcePort", "network",
	"source", "user", "inboundTag", "protocol", "attrs",
}

// SanitizeGeoSelectors removes any geosite:/geoip:/ext: selectors that fail validation against the
// currently active geoip.dat/geosite.dat (for example `geosite:ru` when using runetfreedom's
// geosite.dat, which omits the `RU` category). Rules left with no matchers are dropped rather than
// turning into match-all rules. If nothing is invalid (or JSON fails to parse), configJSON is
// returned verbatim.
func SanitizeGeoSelectors(configJSON string) string {
	if !strings.Contains(configJSON, "geosite:") &&
		!strings.Contains(configJSON, "geoip:") &&
		!strings.Contains(configJSON, "ext:") &&
		!strings.Contains(configJSON, "ext-domain:") &&
		!strings.Contains(configJSON, "ext-site:") &&
		!strings.Contains(configJSON, "ext-ip:") {
		return configJSON
	}

	var root map[string]any
	if err := json.Unmarshal([]byte(configJSON), &root); err != nil {
		return configJSON
	}

	domCache := make(map[string]bool)
	ipCache := make(map[string]bool)
	changed := false

	if routing, ok := root["routing"].(map[string]any); ok {
		if rules, ok := routing["rules"].([]any); ok {
			keptRules := make([]any, 0, len(rules))
			for _, rawRule := range rules {
				rule, ok := rawRule.(map[string]any)
				if !ok {
					keptRules = append(keptRules, rawRule)
					continue
				}
				hadGeoKey := false
				for _, key := range []string{"domain", "domains"} {
					if arr, ok := rule[key].([]any); ok {
						hadGeoKey = true
						filtered, c := filterSelectors(arr, domCache, isDomainSelectorValid)
						if c {
							changed = true
							if len(filtered) == 0 {
								delete(rule, key)
							} else {
								rule[key] = filtered
							}
						}
					}
				}
				if arr, ok := rule["ip"].([]any); ok {
					hadGeoKey = true
					filtered, c := filterSelectors(arr, ipCache, isIPSelectorValid)
					if c {
						changed = true
						if len(filtered) == 0 {
							delete(rule, "ip")
						} else {
							rule["ip"] = filtered
						}
					}
				}
				if hadGeoKey && !hasAnyRuleMatcher(rule) {
					changed = true
					continue
				}
				keptRules = append(keptRules, rule)
			}
			if changed {
				routing["rules"] = keptRules
			}
		}
	}

	if dnsObj, ok := root["dns"].(map[string]any); ok {
		if servers, ok := dnsObj["servers"].([]any); ok {
			keptServers := make([]any, 0, len(servers))
			serversChanged := false
			for _, rawSrv := range servers {
				srv, ok := rawSrv.(map[string]any)
				if !ok {
					keptServers = append(keptServers, rawSrv)
					continue
				}
				dropServer := false
				if doms, ok := srv["domains"].([]any); ok && len(doms) > 0 {
					filtered, c := filterSelectors(doms, domCache, isDomainSelectorValid)
					if c {
						changed = true
						serversChanged = true
						if len(filtered) == 0 {
							dropServer = true
						} else {
							srv["domains"] = filtered
						}
					}
				}
				if dropServer {
					changed = true
					serversChanged = true
					continue
				}
				for _, key := range []string{"expectIPs", "expectedIPs"} {
					if ips, ok := srv[key].([]any); ok {
						filtered, c := filterSelectors(ips, ipCache, isIPSelectorValid)
						if c {
							changed = true
							if len(filtered) == 0 {
								delete(srv, key)
							} else {
								srv[key] = filtered
							}
						}
					}
				}
				keptServers = append(keptServers, srv)
			}
			if serversChanged {
				dnsObj["servers"] = keptServers
			}
		}
		if hosts, ok := dnsObj["hosts"].(map[string]any); ok {
			for k := range hosts {
				if !isDomainSelectorValid(k, domCache) {
					delete(hosts, k)
					changed = true
				}
			}
		}
	}

	if !changed {
		return configJSON
	}
	out, err := json.Marshal(root)
	if err != nil {
		return configJSON
	}
	return string(out)
}

func hasAnyRuleMatcher(rule map[string]any) bool {
	for _, k := range ruleMatcherKeys {
		v, ok := rule[k]
		if !ok || v == nil {
			continue
		}
		switch t := v.(type) {
		case []any:
			if len(t) > 0 {
				return true
			}
		case string:
			if strings.TrimSpace(t) != "" {
				return true
			}
		case map[string]any:
			if len(t) > 0 {
				return true
			}
		default:
			return true
		}
	}
	return false
}

func filterSelectors(arr []any, cache map[string]bool, valid func(string, map[string]bool) bool) ([]any, bool) {
	kept := make([]any, 0, len(arr))
	changed := false
	for _, item := range arr {
		s, ok := item.(string)
		if !ok {
			kept = append(kept, item)
			continue
		}
		if valid(s, cache) {
			kept = append(kept, s)
		} else {
			changed = true
		}
	}
	return kept, changed
}

func isDomainSelectorValid(s string, cache map[string]bool) bool {
	if !strings.HasPrefix(s, "geosite:") &&
		!strings.HasPrefix(s, "ext:") &&
		!strings.HasPrefix(s, "ext-domain:") &&
		!strings.HasPrefix(s, "ext-site:") {
		return true
	}
	if ok, hit := cache[s]; hit {
		return ok
	}
	_, err := geodata.ParseDomainRules([]string{s}, geodata.Domain_Substr)
	ok := err == nil
	cache[s] = ok
	return ok
}

func isIPSelectorValid(s string, cache map[string]bool) bool {
	clean := strings.TrimPrefix(s, "!")
	if !strings.HasPrefix(clean, "geoip:") &&
		!strings.HasPrefix(clean, "ext:") &&
		!strings.HasPrefix(clean, "ext-ip:") {
		return true
	}
	if ok, hit := cache[s]; hit {
		return ok
	}
	_, err := geodata.ParseIPRules([]string{s})
	ok := err == nil
	cache[s] = ok
	return ok
}
