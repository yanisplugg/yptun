package vkauth

import (
	"errors"
	"sync"
	"time"

	"github.com/pion/stun/v4"
)

type StreamCredentialsCache struct {
	creds         TurnCredentials
	mutex         sync.RWMutex
	FetchMu       sync.Mutex
	errorCount    int32
	lastErrorTime int64
}

func (c *StreamCredentialsCache) Lookup(link string, streamID int) (TurnCredentials, []string, bool) {
	c.mutex.RLock()
	defer c.mutex.RUnlock()
	if (link != "" && c.creds.Link != link) || c.creds.Link == "" || !time.Now().Before(c.creds.ExpiresAt) || len(c.creds.ServerAddrs) == 0 {
		return TurnCredentials{}, nil, false
	}
	return c.creds, OrderAddrs(c.creds.ServerAddrs, streamID), true
}

func (c *StreamCredentialsCache) Store(creds TurnCredentials) {
	c.mutex.Lock()
	c.creds = creds
	c.mutex.Unlock()
}

type Store struct {
	mu              sync.RWMutex
	caches          map[int]*StreamCredentialsCache
	streamsPerCache int
}

func NewStore(streamsPerCache int) *Store {
	if streamsPerCache <= 0 {
		streamsPerCache = DefaultStreamsPerCache
	}
	return &Store{
		caches:          make(map[int]*StreamCredentialsCache),
		streamsPerCache: streamsPerCache,
	}
}

// CacheID группирует потоки в блоки по streamsPerCache: 1..N делят один кеш.
func (s *Store) CacheID(streamID int) int {
	if streamID < 1 {
		return 0
	}
	return (streamID - 1) / s.streamsPerCache
}

func (s *Store) Get(streamID int) *StreamCredentialsCache {
	cacheID := s.CacheID(streamID)

	s.mu.RLock()
	cache, exists := s.caches[cacheID]
	s.mu.RUnlock()
	if exists {
		return cache
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	if cache, exists = s.caches[cacheID]; exists {
		return cache
	}
	cache = &StreamCredentialsCache{}
	s.caches[cacheID] = cache
	return cache
}

func (c *StreamCredentialsCache) Invalidate() bool {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	had := c.creds.Username != ""
	c.creds = TurnCredentials{}
	c.errorCount = 0
	c.lastErrorTime = 0
	return had
}

func (c *StreamCredentialsCache) ResetErrors() {
	c.mutex.Lock()
	c.errorCount = 0
	c.mutex.Unlock()
}

func (c *StreamCredentialsCache) RecordAuthError(now int64) (count int32, invalidated bool) {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	if now-c.lastErrorTime > int64(ErrorWindow.Seconds()) {
		c.errorCount = 0
	}
	c.errorCount++
	c.lastErrorTime = now
	count = c.errorCount
	if count >= MaxCacheErrors {
		c.creds = TurnCredentials{}
		c.errorCount = 0
		c.lastErrorTime = 0
		return count, true
	}
	return count, false
}

// OrderAddrs циклически сдвигает список TURN-серверов по streamID для равномерной нагрузки.
func OrderAddrs(addrs []string, streamID int) []string {
	n := len(addrs)
	if n <= 1 {
		return append([]string(nil), addrs...)
	}
	k := streamID % n
	if k < 0 {
		k = 0
	}
	out := make([]string, 0, n)
	out = append(out, addrs[k:]...)
	out = append(out, addrs[:k]...)
	return out
}

func IsAuthError(err error) bool {
	if err == nil {
		return false
	}
	// Код ошибки TURN-сервера типизирован - не парсим текст.
	turnErr, ok := errors.AsType[*stun.TurnError](err)
	if !ok {
		return false
	}
	// 486 означает занятую квоту, а не невалидные реквизиты.
	switch turnErr.ErrorCodeAttr.Code {
	case stun.CodeUnauthorized, stun.CodeWrongCredentials, stun.CodeStaleNonce:
		return true
	default:
		return false
	}
}
