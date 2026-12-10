// Portions adapted from kulikov0/whitelist-bypass (MIT), relay/dion.

package dion

import (
	"net/http"

	"github.com/google/uuid"
)

// The web client's identity, as measured live: every DION call and the
// WebSocket dial carry it. One set, used by the engine too.
const (
	webOrigin = "https://dion.vc"
	apiBase   = "https://api.dion.vc"

	userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
		"(KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36"
)

//nolint:gochecknoglobals // constant header set, read only
var identity = [][2]string{
	{"User-Agent", userAgent},
	{"Accept", "*/*"},
	{"Accept-Language", "en"},
	{"Origin", webOrigin},
	{"Referer", webOrigin + "/"},
	{"Sec-Fetch-Dest", "empty"},
	{"Sec-Fetch-Mode", "cors"},
	{"Sec-Fetch-Site", "same-site"},
	{"d-platform", "web"},
	{"d-browser-type", "Chrome"},
	{"d-browser-version", "147.0.0.0"},
	{"d-device-type", "pc"},
	{"d-device-brand", "Dell"},
	{"d-device-model", "PC"},
	{"d-os", "Windows"},
	{"d-os-version", "10"},
	{"d-screen-width", "1920"},
	{"d-screen-height", "1080"},
}

// Headers sets the Chrome identity and a fresh X-Request-ID on h.
func Headers(h http.Header) {
	for _, kv := range identity {
		h.Set(kv[0], kv[1])
	}
	h.Set("X-Request-ID", RequestID())
}

// RequestID returns a fresh uuid4 for X-Request-ID.
func RequestID() string { return uuid.NewString() }
