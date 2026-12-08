package ktalk

import "net/http"

const (
	// UserAgent is the string the Jitsi library sends on its own WebSocket
	// (j@v0.0.1/internal/xmpp/conn.go:161); the guest path's HTTP calls say the
	// same, so one browser is seen on every connection of a join.
	UserAgent = "Mozilla/5.0 (X11; Linux x86_64; rv:150.0) Gecko/20100101 Firefox/150.0"
	// AcceptLanguage is the library's, from the same block of conn.go.
	AcceptLanguage = "en-US,en;q=0.9"

	acceptAny = "application/json, text/plain, */*"
)

// browserHeaders sets the one browser identity all three calls carry. origin
// is "https://<host>"; body is true for the call that sends a JSON body.
func browserHeaders(h http.Header, origin string, body bool) {
	h.Set("User-Agent", UserAgent)
	h.Set("Accept", acceptAny)
	h.Set("Accept-Language", AcceptLanguage)
	h.Set("Origin", origin)
	h.Set("Referer", origin+"/")
	h.Set("Sec-Fetch-Dest", "empty")
	h.Set("Sec-Fetch-Mode", "cors")
	h.Set("Sec-Fetch-Site", "same-origin")
	if body {
		h.Set("Content-Type", "application/json")
	}
}
