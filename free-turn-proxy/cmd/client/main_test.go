package main

import (
	"os"
	"path/filepath"
	"testing"

	"github.com/samosvalishe/free-turn-proxy/internal/logx"
	"github.com/samosvalishe/free-turn-proxy/internal/provider/vk"
	"github.com/samosvalishe/free-turn-proxy/internal/statedir"
)

func TestResolveVKSessionPriority(t *testing.T) {
	dir := t.TempDir()
	statedir.SetDir(dir)
	t.Cleanup(func() { statedir.SetDir("") })

	logger := logx.Nop()

	// Без источников - ошибка.
	t.Setenv("VK_COOKIES", "")
	t.Setenv("VK_USER_AGENT", "")
	if _, _, err := resolveVKSession("", logger); err == nil {
		t.Fatal("resolveVKSession(empty) = nil, want error")
	}

	// VK_COOKIES + VK_USER_AGENT сохраняются в statedir.
	t.Setenv("VK_COOKIES", "Cookie: remixsid=fromenv")
	t.Setenv("VK_USER_AGENT", "EnvUA/1.0")
	s, paths, err := resolveVKSession("", logger)
	if err != nil {
		t.Fatalf("resolveVKSession(env) err = %v", err)
	}
	if s.Cookies != "remixsid=fromenv" || s.UserAgent != "EnvUA/1.0" {
		t.Fatalf("env session = %+v", s)
	}
	if len(paths) != 1 || filepath.Dir(paths[0]) != dir {
		t.Fatalf("env paths = %v, want inside %s", paths, dir)
	}

	// Загрузка из statedir при пустом VK_COOKIES.
	t.Setenv("VK_COOKIES", "")
	t.Setenv("VK_USER_AGENT", "")
	s, _, err = resolveVKSession("", logger)
	if err != nil {
		t.Fatalf("resolveVKSession(statedir) err = %v", err)
	}
	if s.Cookies != "remixsid=fromenv" || s.UserAgent != "EnvUA/1.0" {
		t.Fatalf("statedir session = %+v", s)
	}

	// -vk-cookies-file имеет приоритет над VK_COOKIES и statedir.
	filePath := filepath.Join(t.TempDir(), "custom.txt")
	if werr := os.WriteFile(filePath, []byte("remixsid=fromfile"), 0o600); werr != nil {
		t.Fatal(werr)
	}
	t.Setenv("VK_COOKIES", "remixsid=ignored")
	s, paths, err = resolveVKSession(filePath, logger)
	if err != nil {
		t.Fatalf("resolveVKSession(file) err = %v", err)
	}
	if s.Cookies != "remixsid=fromfile" {
		t.Fatalf("file session = %+v", s)
	}
	if len(paths) != 1 || paths[0] != filePath {
		t.Fatalf("file paths = %v, want [%s]", paths, filePath)
	}

	// Некорректный UA с переносом строки отбрасывается.
	t.Setenv("VK_COOKIES", "remixsid=ua_check")
	t.Setenv("VK_USER_AGENT", "BadUA\r\nX-Inject: 1")
	s, _, err = resolveVKSession("", logger)
	if err != nil {
		t.Fatalf("resolveVKSession(bad ua) err = %v", err)
	}
	if s.UserAgent != "" {
		t.Fatalf("UserAgent with CRLF was kept: %q", s.UserAgent)
	}
	if _, ok := vk.LoadSession(vk.DefaultSessionPaths()); !ok {
		t.Fatal("expected saved session in statedir")
	}
}
