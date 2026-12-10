// Portions adapted from kulikov0/whitelist-bypass (MIT), relay/dion.

package dion

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"

	"github.com/openlibrecommunity/olcrtc/internal/protect"
)

const (
	bodyLimit   = 1 << 20
	errorLimit  = 512
	lookupPath  = "/conference/v1/events/slug/"
	registerURL = "/platform/v1/users/register/guest"
)

var (
	// ErrRoomGone is wrapped by Issue when the lookup answers 404.
	ErrRoomGone = errors.New("dion: room gone")
	// ErrAPI is an answer of the API that is neither a success nor a gone room.
	ErrAPI = errors.New("dion: api error")
)

type event struct {
	ID   string `json:"id"`
	Slug string `json:"slug"`
}

type guest struct {
	AccessToken string `json:"access_token"`
}

// call sends one request with the web client's identity and decodes a 200 or
// 201 JSON answer into out. Errors carry the status and a bounded, redacted
// body; notFound is wrapped when the API answers 404.
func call(ctx context.Context, client *http.Client, method, target string, body, out any, notFound error) error {
	var rd io.Reader
	if body != nil {
		raw, err := json.Marshal(body)
		if err != nil {
			return fmt.Errorf("encode request: %w", err)
		}
		rd = bytes.NewReader(raw)
	}
	req, err := http.NewRequestWithContext(ctx, method, target, rd)
	if err != nil {
		return fmt.Errorf("build request: %w", err)
	}
	Headers(req.Header)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := client.Do(req)
	if err != nil {
		return fmt.Errorf("do request: %w", redactURL(err))
	}
	defer func() { _ = resp.Body.Close() }()

	switch {
	case resp.StatusCode == http.StatusNotFound && notFound != nil:
		return fmt.Errorf("status 404: %w", notFound)
	case resp.StatusCode != http.StatusOK && resp.StatusCode != http.StatusCreated:
		return fmt.Errorf("status: %w", protect.StatusError(ErrAPI, resp, errorLimit))
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, bodyLimit)).Decode(out); err != nil {
		return fmt.Errorf("decode response: %w", err)
	}
	return nil
}

// lookup finds the event behind a slug; anonymous.
func lookup(ctx context.Context, client *http.Client, api, slug string) (event, error) {
	var ev event
	err := call(ctx, client, http.MethodGet, api+lookupPath+url.PathEscape(slug), nil, &ev, ErrRoomGone)
	if err != nil {
		return event{}, err
	}
	if ev.ID == "" {
		return event{}, fmt.Errorf("lookup: no event id: %w", ErrAPI)
	}
	return ev, nil
}

// registerGuest makes an anonymous guest for the event and returns its token.
func registerGuest(ctx context.Context, client *http.Client, api, eventID, name string) (string, error) {
	var g guest
	body := map[string]string{"event_id": eventID, "name": name}
	if err := call(ctx, client, http.MethodPost, api+registerURL, body, &g, nil); err != nil {
		return "", err
	}
	if g.AccessToken == "" {
		return "", fmt.Errorf("register: no access token: %w", ErrAPI)
	}
	return g.AccessToken, nil
}

// redactURL drops the request URL a *url.Error carries: the lookup's holds the
// room's slug.
func redactURL(err error) error {
	var uerr *url.Error
	if errors.As(err, &uerr) {
		return fmt.Errorf("%s: %w", uerr.Op, uerr.Err)
	}
	return err
}
