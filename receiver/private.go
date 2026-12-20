package main

import (
	"crypto/ed25519"
	"encoding/base64"
	"encoding/json"
	"io"
	"math"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Offset in the recording (seconds), coarse latitude/longitude, age (ms), accuracy (m).
func validPlace(value string) bool {
	if len(value) > 512 {
		return false
	}
	samples := strings.Split(value, ";")
	if len(samples) > 7 {
		return false
	}
	prev := -300
	for _, s := range samples {
		offset, fix, ok := strings.Cut(s, ",")
		if !ok {
			return false
		}
		if len(samples) == 1 && strings.Count(s, ",") == 3 {
			return validFix(s)
		}
		secs, err := strconv.Atoi(offset)
		if err != nil || secs < 0 || secs > 1800 || secs-prev < 300 || !validFix(fix) {
			return false
		}
		prev = secs
	}
	return true
}

func validFix(value string) bool {
	fields := strings.Split(value, ",")
	if len(value) > 80 || len(fields) != 4 {
		return false
	}
	lat, e1 := strconv.ParseFloat(fields[0], 64)
	lon, e2 := strconv.ParseFloat(fields[1], 64)
	age, e3 := strconv.Atoi(fields[2])
	accuracy, e4 := strconv.Atoi(fields[3])
	return e1 == nil && e2 == nil && e3 == nil && e4 == nil && math.Abs(lat) <= 90 && math.Abs(lon) <= 180 && age >= 0 && age <= 600000 && accuracy > 0 && accuracy <= 500
}

var noncePattern = regexp.MustCompile("^[0-9a-f]{32}$")

// The reader has a different identity and cannot write with its key.
// No credentials, recording names or coordinates in URLs or access logs.
func withWorker(next http.Handler, dir string, key ed25519.PublicKey) http.Handler {
	var mu sync.Mutex
	seen := map[string]int64{}
	authorize := func(r *http.Request) string {
		b, err := io.ReadAll(io.LimitReader(r.Body, 257))
		if err != nil || len(b) > 256 {
			return ""
		}
		sig, err := base64.StdEncoding.DecodeString(r.Header.Get("X-Signature"))
		if err != nil || !ed25519.Verify(key, b, sig) {
			return ""
		}
		parts := strings.Split(string(b), "\n")
		if len(parts) != 3 || !noncePattern.MatchString(parts[1]) {
			return ""
		}
		ts, err := strconv.ParseInt(parts[0], 10, 64)
		now := time.Now().Unix()
		if err != nil || ts < now-60 || ts > now+60 {
			return ""
		}
		mu.Lock()
		defer mu.Unlock()
		for k, v := range seen {
			if v < now {
				delete(seen, k)
			}
		}
		if _, ok := seen[parts[1]]; ok {
			return ""
		}
		seen[parts[1]] = ts + 60
		return parts[2]
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/worker" {
			next.ServeHTTP(w, r)
			return
		}
		w.Header().Set("Cache-Control", "private, no-store")
		if r.Method != "POST" {
			http.NotFound(w, r)
			return
		}
		name := authorize(r)
		if name == "list" {
			entries, err := os.ReadDir(dir)
			if err != nil {
				w.WriteHeader(500)
				return
			}
			names := []string{}
			for _, e := range entries {
				if e.Type().IsRegular() && audioName.MatchString(e.Name()) && !strings.HasPrefix(e.Name(), "chunk_2000-01-01_") {
					names = append(names, e.Name())
				}
			}
			w.Header().Set("Content-Type", "application/json")
			json.NewEncoder(w).Encode(names)
			return
		}
		if !audioName.MatchString(name) {
			http.NotFound(w, r)
			return
		}
		path := filepath.Join(dir, name)
		f, err := os.Open(path)
		if err != nil {
			http.NotFound(w, r)
			return
		}
		defer f.Close()
		st, err := f.Stat()
		if err != nil || !st.Mode().IsRegular() || st.Size() > maxSize {
			w.WriteHeader(500)
			return
		}
		if p, err := os.ReadFile(path + ".place"); err == nil && validPlace(string(p)) {
			w.Header().Set("X-Place", string(p))
		}
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Content-Length", strconv.FormatInt(st.Size(), 10))
		io.Copy(w, f)
	})
}
