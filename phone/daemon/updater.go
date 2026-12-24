package main

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	releasesURL = "https://api.github.com/repos/IsaakRichards/WearOut/releases/latest"
	filesURL    = "https://github.com/IsaakRichards/WearOut/releases/download/"
	maxPackage  = 100 << 20
)

// Updater fetches new versions from GitHub. Installing is left to Sailfish, which asks first.
type Updater struct {
	Version   string
	Dir       string
	latestURL string
	filesURL  string
	client    *http.Client

	mu    sync.Mutex
	state UpdateState
	file  asset
}

type UpdateState struct {
	Phase   string `json:"phase"`   // "", checking, current, available, downloading, ready, failed
	Version string `json:"version"` // the version on offer
	Percent int    `json:"percent"`
	Path    string `json:"path"` // of the downloaded package
	Why     string `json:"why"`
}

type asset struct {
	Name   string `json:"name"`
	Size   int64  `json:"size"`
	Digest string `json:"digest"`
	URL    string `json:"browser_download_url"`
}

func NewUpdater(version, dir string) *Updater {
	return &Updater{Version: version, Dir: dir, latestURL: releasesURL, filesURL: filesURL, client: &http.Client{}}
}

func (u *Updater) State() UpdateState {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.state
}

// begin moves to a working phase unless work is already going on.
func (u *Updater) begin(phase string) bool {
	u.mu.Lock()
	defer u.mu.Unlock()
	if u.state.Phase == "checking" || u.state.Phase == "downloading" {
		return false
	}
	u.state = UpdateState{Phase: phase, Version: u.state.Version}
	return true
}

func (u *Updater) set(s UpdateState) {
	u.mu.Lock()
	u.state = s
	u.mu.Unlock()
}

func (u *Updater) fail(why string, err error) {
	log.Print("Update: ", err)
	u.set(UpdateState{Phase: "failed", Why: why})
}

// Check looks for a newer release and returns its version, or "".
func (u *Updater) Check() string {
	if !u.begin("checking") {
		return ""
	}
	latest, file, err := u.latest()
	if err != nil {
		u.fail("Could not reach GitHub", err)
		return ""
	}
	if !newer(latest, u.Version) {
		u.set(UpdateState{Phase: "current"})
		return ""
	}
	u.mu.Lock()
	u.file = file
	u.state = UpdateState{Phase: "available", Version: latest}
	u.mu.Unlock()
	return latest
}

func (u *Updater) latest() (string, asset, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	body, err := u.get(ctx, u.latestURL)
	if err != nil {
		return "", asset{}, err
	}
	defer body.Close()
	var release struct {
		Tag    string  `json:"tag_name"`
		Assets []asset `json:"assets"`
	}
	if err := json.NewDecoder(io.LimitReader(body, 1<<20)).Decode(&release); err != nil {
		return "", asset{}, err
	}
	v := strings.TrimPrefix(release.Tag, "v")
	for _, a := range release.Assets {
		if strings.HasPrefix(a.Name, "harbour-wearout-"+v+"-") && strings.HasSuffix(a.Name, ".aarch64.rpm") {
			return v, a, nil
		}
	}
	return "", asset{}, fmt.Errorf("release %q has no phone package", release.Tag)
}

func (u *Updater) get(ctx context.Context, url string) (io.ReadCloser, error) {
	request, err := http.NewRequestWithContext(ctx, "GET", url, nil)
	if err != nil {
		return nil, err
	}
	request.Header.Set("User-Agent", "WearOut/"+u.Version)
	response, err := u.client.Do(request)
	if err != nil {
		return nil, err
	}
	if response.StatusCode != http.StatusOK {
		response.Body.Close()
		return nil, errors.New("GitHub answered " + response.Status)
	}
	return response.Body, nil
}

// Download fetches the version found by Check and verifies it.
func (u *Updater) Download() {
	u.mu.Lock()
	file, v := u.file, u.state.Version
	u.mu.Unlock()
	if file.Name == "" || v == "" || !u.begin("downloading") {
		return
	}
	path, err := u.download(file, func(percent int) {
		u.set(UpdateState{Phase: "downloading", Version: v, Percent: percent})
	})
	if err != nil {
		u.fail("The download failed", err)
		return
	}
	log.Print("Update ", v, " downloaded")
	u.set(UpdateState{Phase: "ready", Version: v, Percent: 100, Path: path})
}

func (u *Updater) download(file asset, progress func(int)) (string, error) {
	want, ok := strings.CutPrefix(file.Digest, "sha256:")
	if !ok || !strings.HasPrefix(file.URL, u.filesURL) || file.Name != filepath.Base(file.Name) ||
		file.Size <= 0 || file.Size > maxPackage {
		return "", errors.New("the release's package looks wrong")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Minute)
	defer cancel()
	body, err := u.get(ctx, file.URL)
	if err != nil {
		return "", err
	}
	defer body.Close()

	if err := os.MkdirAll(u.Dir, 0o755); err != nil {
		return "", err
	}
	part, err := os.CreateTemp(u.Dir, ".wearout-*.part")
	if err != nil {
		return "", err
	}
	defer os.Remove(part.Name())
	defer part.Close()

	sum := sha256.New()
	var done int64
	buffer := make([]byte, 64*1024)
	for {
		n, err := body.Read(buffer)
		if done += int64(n); done > file.Size {
			return "", errors.New("the download is too long")
		}
		sum.Write(buffer[:n])
		if _, err := part.Write(buffer[:n]); err != nil {
			return "", err
		}
		progress(int(done * 100 / file.Size))
		if err == io.EOF {
			break
		}
		if err != nil {
			return "", err
		}
	}
	if hex.EncodeToString(sum.Sum(nil)) != want {
		return "", errors.New("the download is damaged")
	}
	if err := part.Chmod(0o644); err != nil {
		return "", err
	}
	path := filepath.Join(u.Dir, file.Name)
	return path, os.Rename(part.Name(), path)
}

// newer compares versions such as 0.10.1. Anything else is never newer.
func newer(a, b string) bool {
	x, ok1 := numbers(a)
	y, ok2 := numbers(b)
	if !ok1 || !ok2 {
		return false
	}
	for i := range x {
		if x[i] != y[i] {
			return x[i] > y[i]
		}
	}
	return false
}

func numbers(v string) (n [3]int, ok bool) {
	parts := strings.Split(v, ".")
	if len(parts) != 3 {
		return n, false
	}
	for i, p := range parts {
		var err error
		if n[i], err = strconv.Atoi(p); err != nil || n[i] < 0 {
			return n, false
		}
	}
	return n, true
}
