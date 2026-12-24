package main

import (
	"os"
	"path/filepath"
	"strings"
	"sync"
)

const maxLog = 128 * 1024

// LogFile keeps the log where the app can read it: the system journal needs root.
type LogFile struct {
	Path string
	mu   sync.Mutex
}

func (l *LogFile) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if info, err := os.Stat(l.Path); err == nil && info.Size() > maxLog {
		os.Rename(l.Path, l.Path+".old")
	}
	f, err := os.OpenFile(l.Path, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
	if os.IsNotExist(err) {
		os.MkdirAll(filepath.Dir(l.Path), 0o700)
		f, err = os.OpenFile(l.Path, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
	}
	if err == nil {
		f.Write(p)
		f.Close()
	}
	return len(p), nil // a full disk must not stop the daemon
}

// Tail returns the last lines, newest first.
func (l *LogFile) Tail(count int) string {
	l.mu.Lock()
	defer l.mu.Unlock()
	b, _ := os.ReadFile(l.Path)
	lines := strings.Split(strings.TrimSpace(string(b)), "\n")
	lines = lines[max(0, len(lines)-count):]
	for i, j := 0, len(lines)-1; i < j; i, j = i+1, j-1 {
		lines[i], lines[j] = lines[j], lines[i]
	}
	return strings.Join(lines, "\n")
}
