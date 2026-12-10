package mobile

// olcrtcVersion identifies the vendored olcRTC core build (upstream commit + update date). Bump it
// whenever the core is re-synced from upstream; surfaced in the app's settings.
const olcrtcVersion = "2026.12.08-v0.17.0"

// Version returns the olcRTC core version for display in the app.
func Version() string { return olcrtcVersion }
