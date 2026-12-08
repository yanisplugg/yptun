package jitsi

import (
	"bytes"
	"fmt"
	"io"
	"log"
	"os"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/openlibrecommunity/olcrtc/internal/logger"
)

// ai-generated: whole file (Kontur Talk engine, Task 4): captures every
// place the engine and the library write to.

// logCapture is what the engine and the library wrote, safe to read while
// they still write.
type logCapture struct {
	mu     sync.Mutex
	buf    bytes.Buffer
	stderr *os.File // the write end of the pipe os.Stderr was swapped for
	syncs  int
}

func (c *logCapture) Write(p []byte) (int, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.buf.Write(p)
}

// String is the text so far. It first sends a marker down the os.Stderr pipe
// and waits for it to arrive, so what the library wrote to stderr before the
// call is in the text.
func (c *logCapture) String() string {
	c.mu.Lock()
	c.syncs++
	marker := fmt.Sprintf("\x00capture-sync-%d\x00", c.syncs)
	c.mu.Unlock()
	_, _ = c.stderr.WriteString(marker)
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		c.mu.Lock()
		text := c.buf.String()
		c.mu.Unlock()
		if strings.Contains(text, marker) {
			return syncMarkers.ReplaceAllString(text, "")
		}
		time.Sleep(time.Millisecond)
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return syncMarkers.ReplaceAllString(c.buf.String(), "")
}

var syncMarkers = regexp.MustCompile("\x00capture-sync-\\d+\x00")

// captureLogs sends the std logger and the engine's logger (verbose) and
// os.Stderr to the capture it returns, until the test ends.
func captureLogs(t *testing.T) *logCapture {
	t.Helper()
	w := &logCapture{}
	prevOut, prevVerbose, prevErr := log.Writer(), logger.IsVerbose(), os.Stderr
	log.SetOutput(w)
	logger.SetVerbose(true)
	r, pw, err := os.Pipe()
	if err != nil {
		t.Fatal(err)
	}
	os.Stderr = pw
	w.stderr = pw
	done := make(chan struct{})
	go func() {
		defer close(done)
		_, _ = io.Copy(w, r)
	}()
	t.Cleanup(func() {
		os.Stderr = prevErr
		_ = pw.Close()
		<-done
		_ = r.Close()
		log.SetOutput(prevOut)
		logger.SetVerbose(prevVerbose)
	})
	return w
}
