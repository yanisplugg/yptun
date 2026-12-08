// Package dion issues guest credentials for DION video meetings (dion.vc).
package dion

import (
	"context"
	"net/http"
	"net/url"
	"strings"

	"github.com/openlibrecommunity/olcrtc/internal/auth"
	"github.com/openlibrecommunity/olcrtc/internal/protect"
)

const defaultName = "Guest"

// Provider produces dion engine credentials. api overrides the API base;
// only tests set it.
type Provider struct {
	api string
}

// New returns a DION auth provider against the production API.
func New() Provider { return Provider{} }

// Engine reports which engine consumes credentials from this provider.
func (Provider) Engine() string { return "dion" }

// DefaultServiceURL returns the DION web origin.
func (Provider) DefaultServiceURL() string { return webOrigin }

func (Provider) newClient(cfg auth.Config) *http.Client {
	resolver := cfg.Resolver
	if resolver == nil {
		resolver = protect.NewResolver(cfg.DNSServer)
	}
	return protect.NewHTTPClient(resolver)
}

// Issue registers a new guest in the room named by cfg.RoomURL and returns
// its join link, the guest's access token and Extra{event_id, slug, api}.
// Every call makes a new guest.
func (p Provider) Issue(ctx context.Context, cfg auth.Config) (auth.Credentials, error) {
	slug := ParseRoom(cfg.RoomURL)
	if slug == "" {
		return auth.Credentials{}, auth.ErrRoomIDRequired
	}
	api := p.api
	if api == "" {
		api = apiBase
	}
	client := p.newClient(cfg)
	defer client.CloseIdleConnections()

	ev, err := lookup(ctx, client, api, slug)
	if err != nil {
		return auth.Credentials{}, err
	}
	name := cfg.Name
	if name == "" {
		name = defaultName
	}
	token, err := registerGuest(ctx, client, api, ev.ID, name)
	if err != nil {
		return auth.Credentials{}, err
	}
	return auth.Credentials{
		URL:   webOrigin + "/event/" + slug,
		Token: token,
		Extra: map[string]string{"event_id": ev.ID, "slug": slug, "api": api},
	}, nil
}

// ParseRoom returns the slug of a bare slug, a https://dion.vc/event/<slug>
// link (query allowed) or a dion://<slug> link; "" when s is none of them.
func ParseRoom(s string) string {
	s = strings.TrimSpace(s)
	if s == "" {
		return ""
	}
	if !strings.Contains(s, "://") {
		return validSlug(s)
	}
	u, err := url.Parse(s)
	if err != nil {
		return ""
	}
	switch u.Scheme {
	case "dion":
		return validSlug(u.Host)
	case "https":
		if u.Host != "dion.vc" {
			return ""
		}
		rest, ok := strings.CutPrefix(u.Path, "/event/")
		if !ok {
			return ""
		}
		return validSlug(strings.TrimSuffix(rest, "/"))
	}
	return ""
}

func validSlug(s string) string {
	if s == "" {
		return ""
	}
	for _, r := range s {
		if (r < 'a' || r > 'z') && (r < 'A' || r > 'Z') && (r < '0' || r > '9') && r != '-' && r != '_' {
			return ""
		}
	}
	return s
}
