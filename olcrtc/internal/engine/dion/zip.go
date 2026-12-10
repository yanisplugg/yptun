// Portions adapted from kulikov0/whitelist-bypass (MIT), relay/dion.

package dion

import (
	"bytes"
	"compress/gzip"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
)

// maxZipBody bounds a decoded body so a hostile frame cannot inflate without limit.
const maxZipBody = 8 << 20

// zipEncode is DION's body format: JSON, gzip, standard base64.
func zipEncode(v any) (string, error) {
	plain, err := json.Marshal(v)
	if err != nil {
		return "", fmt.Errorf("dion: zip marshal: %w", err)
	}
	var packed bytes.Buffer
	gz := gzip.NewWriter(&packed)
	if _, err := gz.Write(plain); err != nil {
		return "", fmt.Errorf("dion: zip write: %w", err)
	}
	if err := gz.Close(); err != nil {
		return "", fmt.Errorf("dion: zip close: %w", err)
	}
	return base64.StdEncoding.EncodeToString(packed.Bytes()), nil
}

// zipDecode reverses zipEncode into out.
func zipDecode(s string, out any) error {
	raw, err := base64.StdEncoding.DecodeString(s)
	if err != nil {
		return fmt.Errorf("dion: zip base64: %w", err)
	}
	gz, err := gzip.NewReader(bytes.NewReader(raw))
	if err != nil {
		return fmt.Errorf("dion: zip gzip: %w", err)
	}
	defer func() { _ = gz.Close() }()
	plain, err := io.ReadAll(io.LimitReader(gz, maxZipBody))
	if err != nil {
		return fmt.Errorf("dion: zip read: %w", err)
	}
	if err := json.Unmarshal(plain, out); err != nil {
		return fmt.Errorf("dion: zip unmarshal: %w", err)
	}
	return nil
}
