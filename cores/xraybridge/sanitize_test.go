package xraybridge

import (
	"os"
	"strings"
	"testing"

	"github.com/xtls/xray-core/infra/conf/serial"
)

func TestSanitizeGeoSelectorsDropsMissingCategoryAndLoads(t *testing.T) {
	// Point xray.location.asset to the local geo dir if available; if not, everything geoip/geosite
	// is missing and should be stripped cleanly without breaking LoadJSONConfig.
	geoDir := `C:\Users\Stanislav\AppData\Roaming\YPtun\geo`
	if _, err := os.Stat(geoDir); err == nil {
		SetAssetPath(geoDir)
		defer SetAssetPath("")
	} else {
		SetAssetPath(t.TempDir())
		defer SetAssetPath("")
	}

	raw := `{
		"log": {"loglevel": "warning"},
		"inbounds": [{"tag": "socks", "listen": "127.0.0.1", "port": 10808, "protocol": "socks"}],
		"outbounds": [
			{"tag": "proxy", "protocol": "freedom"},
			{"tag": "direct", "protocol": "freedom"}
		],
		"routing": {
			"domainStrategy": "IPIfNonMatch",
			"rules": [
				{"type": "field", "domain": ["geosite:ru", "domain:ru", "domain:vk.com"], "outboundTag": "direct"},
				{"type": "field", "domain": ["geosite:nonexistent-category-xyz"], "outboundTag": "direct"},
				{"type": "field", "ip": ["geoip:private"], "outboundTag": "direct"}
			]
		}
	}`

	sanitized := SanitizeGeoSelectors(raw)
	if strings.Contains(sanitized, "geosite:ru") {
		t.Fatalf("expected geosite:ru to be removed, got: %s", sanitized)
	}
	if strings.Contains(sanitized, "geosite:nonexistent-category-xyz") {
		t.Fatalf("expected nonexistent category to be removed, got: %s", sanitized)
	}
	if !strings.Contains(sanitized, "domain:ru") {
		t.Fatalf("expected domain:ru to be preserved, got: %s", sanitized)
	}
	if _, err := serial.LoadJSONConfig(strings.NewReader(sanitized)); err != nil {
		t.Fatalf("LoadJSONConfig failed after sanitize: %v\nconfig: %s", err, sanitized)
	}
}
