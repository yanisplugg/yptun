package vkauth

import (
	"encoding/json"
	"errors"
	"os"
	"strings"
	"time"

	fhttp "github.com/bogdanfinn/fhttp"
	"github.com/samosvalishe/free-turn-proxy/internal/statedir"
)

// ErrInvalidCookies возвращается при пустой или не содержащей пар name=value строке кук.
var ErrInvalidCookies = errors.New("vk: empty or invalid cookies")

type cookieEntry struct {
	name  string
	value string
}

// cookieStore хранит плоский упорядоченный набор кук VK и применяет Set-Cookie ротацию.
type cookieStore struct {
	entries []cookieEntry
	index   map[string]int
}

func newCookieStore(raw string) *cookieStore {
	s := &cookieStore{index: make(map[string]int)}
	s.setAll(raw)
	return s
}

func (s *cookieStore) setAll(raw string) {
	s.entries = s.entries[:0]
	clear(s.index)
	raw = stripCookiePrefix(raw)
	for part := range strings.SplitSeq(raw, ";") {
		name, val, ok := parseCookiePair(part)
		if !ok {
			continue
		}
		if idx, exists := s.index[name]; exists {
			s.entries[idx].value = val
			continue
		}
		s.index[name] = len(s.entries)
		s.entries = append(s.entries, cookieEntry{name: name, value: val})
	}
}

func (s *cookieStore) empty() bool { return len(s.entries) == 0 }

func (s *cookieStore) clear() {
	s.entries = s.entries[:0]
	clear(s.index)
}

func (s *cookieStore) header() string {
	if len(s.entries) == 0 {
		return ""
	}
	var b strings.Builder
	for i, e := range s.entries {
		if i > 0 {
			b.WriteString("; ")
		}
		b.WriteString(e.name)
		b.WriteByte('=')
		b.WriteString(e.value)
	}
	return b.String()
}

// merge применяет Set-Cookie от VK: удаляет истёкшие/DELETED куки и обновляет изменённые.
func (s *cookieStore) merge(cookies []*fhttp.Cookie, now time.Time) bool {
	if len(cookies) == 0 {
		return false
	}
	changed := false
	for _, c := range cookies {
		if c == nil || c.Name == "" {
			continue
		}
		if isCookieExpired(c, now) {
			if s.delete(c.Name) {
				changed = true
			}
			continue
		}
		if idx, exists := s.index[c.Name]; exists {
			if s.entries[idx].value != c.Value {
				s.entries[idx].value = c.Value
				changed = true
			}
			continue
		}
		s.index[c.Name] = len(s.entries)
		s.entries = append(s.entries, cookieEntry{name: c.Name, value: c.Value})
		changed = true
	}
	return changed
}

func (s *cookieStore) delete(name string) bool {
	idx, exists := s.index[name]
	if !exists {
		return false
	}
	s.entries = append(s.entries[:idx], s.entries[idx+1:]...)
	delete(s.index, name)
	for i := idx; i < len(s.entries); i++ {
		s.index[s.entries[i].name] = i
	}
	return true
}

func isCookieExpired(c *fhttp.Cookie, now time.Time) bool {
	if c.MaxAge < 0 {
		return true
	}
	if !c.Expires.IsZero() && !c.Expires.After(now) {
		return true
	}
	return strings.EqualFold(c.Value, "DELETED")
}

func cookieMatchesHostPath(c *fhttp.Cookie, host string) bool {
	if c == nil || c.Name == "" {
		return false
	}
	if c.Path != "" && c.Path != "/" {
		return false
	}
	dom := strings.ToLower(strings.TrimPrefix(strings.TrimSpace(c.Domain), "."))
	if dom == "" {
		return true
	}
	h := strings.ToLower(strings.TrimSpace(host))
	if h == "" {
		return true
	}
	return h == dom || strings.HasSuffix(h, "."+dom)
}

func filterCookiesForHost(cookies []*fhttp.Cookie, host string) []*fhttp.Cookie {
	if len(cookies) == 0 {
		return nil
	}
	out := make([]*fhttp.Cookie, 0, len(cookies))
	for _, c := range cookies {
		if cookieMatchesHostPath(c, host) {
			out = append(out, c)
		}
	}
	return out
}

func sanitizeUA(ua string) string {
	ua = strings.TrimSpace(ua)
	if strings.ContainsAny(ua, "\r\n") {
		return ""
	}
	return ua
}

func isVKHost(host string) bool {
	host = strings.ToLower(strings.TrimSpace(host))
	return host == "vk.ru" || strings.HasSuffix(host, ".vk.ru") ||
		host == "vk.com" || strings.HasSuffix(host, ".vk.com")
}

func stripCookiePrefix(raw string) string {
	s := strings.TrimSpace(raw)
	if len(s) >= len("cookie:") && strings.EqualFold(s[:len("cookie:")], "cookie:") {
		s = strings.TrimSpace(s[len("cookie:"):])
	}
	return s
}

func parseCookiePair(part string) (name, val string, ok bool) {
	part = strings.TrimSpace(part)
	if part == "" {
		return "", "", false
	}
	name, val, ok = strings.Cut(part, "=")
	if !ok {
		return "", "", false
	}
	name = strings.TrimSpace(name)
	val = strings.TrimSpace(val)
	if name == "" || strings.ContainsAny(name, "\r\n") || strings.ContainsAny(val, "\r\n") {
		return "", "", false
	}
	return name, val, true
}

// ParseSessionInput принимает либо JSON vk_session.json, либо сырую строку Cookie.
func ParseSessionInput(raw string) (SessionData, error) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return SessionData{}, ErrInvalidCookies
	}
	var data SessionData
	if strings.HasPrefix(trimmed, "{") {
		if err := json.Unmarshal([]byte(trimmed), &data); err != nil {
			return SessionData{}, ErrInvalidCookies
		}
	} else {
		data.Cookies = trimmed
	}
	store := newCookieStore(data.Cookies)
	if store.empty() {
		return SessionData{}, ErrInvalidCookies
	}
	data.Cookies = store.header()
	data.UserAgent = sanitizeUA(data.UserAgent)
	return data, nil
}

// LoadSessionFile читает файл сессии по явному пути (JSON или строка кук).
func LoadSessionFile(path string) (SessionData, error) {
	b, err := os.ReadFile(path) //nolint:gosec // путь задаёт пользователь через флаг
	if err != nil {
		return SessionData{}, err
	}
	return ParseSessionInput(string(b))
}

// LoadSession ищет первую валидную сессию по списку путей statedir.
func LoadSession(paths []string) (SessionData, bool) {
	for _, b := range statedir.ReadEach(paths) {
		if s, err := ParseSessionInput(string(b)); err == nil {
			return s, true
		}
	}
	return SessionData{}, false
}

// SaveSession атомарно сохраняет сессию в первый доступный путь с правами 0600.
func SaveSession(paths []string, s SessionData) bool {
	if len(paths) == 0 || strings.TrimSpace(s.Cookies) == "" {
		return false
	}
	b, err := json.Marshal(s)
	if err != nil {
		return false
	}
	return statedir.WriteFirst(paths, b)
}

// ClearSession удаляет файлы сессии по всем путям.
func ClearSession(paths []string) error {
	return statedir.RemoveAll(paths)
}
