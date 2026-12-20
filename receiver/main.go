// Standalone watch receiver with optional authenticated worker. Deploy one instance and one private volume per watch.
package main

import (
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"syscall"
	"time"
)

const maxSize = 64 << 20

var audioName = regexp.MustCompile(`^chunk_[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}(_[0-9]{3})?(\.m4a|(_(capture|final)_[0-9]+)?\.wav)$`)

func receiver(dir string, key *ecdsa.PublicKey) http.Handler {
	slots := make(chan struct{}, 2)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		if r.Method == "GET" && r.URL.Path == "/healthz" {
			w.WriteHeader(204)
			return
		}
		name := filepath.Base(r.URL.Path)
		if r.Method != "PUT" || r.URL.Path != "/v1/audio/"+name || !audioName.MatchString(name) {
			http.NotFound(w, r)
			return
		}
		if r.ContentLength <= 0 || r.ContentLength > maxSize {
			w.WriteHeader(413)
			return
		}
		sha := r.Header.Get("X-SHA256")
		msg := fmt.Sprintf("clawhark-v1\n%s\n%d\n%s", name, r.ContentLength, sha)
		place := r.Header.Get("X-Place")
		if place != "" {
			if !validPlace(place) {
				w.WriteHeader(422)
				return
			}
			msg += "\n" + place
		}
		digest := sha256.Sum256([]byte(msg))
		sign, e := base64.StdEncoding.DecodeString(r.Header.Get("X-Signature"))
		if e != nil || len(sha) != 64 || !ecdsa.VerifyASN1(key, digest[:], sign) {
			w.WriteHeader(401)
			return
		}
		select {
		case slots <- struct{}{}:
			defer func() { <-slots }()
		default:
			w.WriteHeader(429)
			return
		}
		code := save(dir, name, r.Body, r.ContentLength, sha, place)
		w.WriteHeader(code)
		if code == 200 || code == 201 {
			fmt.Fprintf(w, "stored %s %d %s", name, r.ContentLength, sha)
		}
	})
}

func matches(path string, size int64, sha string) bool {
	f, e := os.Open(path)
	if e != nil {
		return false
	}
	defer f.Close()
	h := sha256.New()
	n, e := io.Copy(h, f)
	return e == nil && n == size && hex.EncodeToString(h.Sum(nil)) == sha
}

func save(dir, name string, body io.Reader, size int64, sha string, place string) int {
	var fs syscall.Statfs_t
	if syscall.Statfs(dir, &fs) != nil || uint64(fs.Bavail)*uint64(fs.Bsize) < uint64(2<<30+size) {
		return 507
	}
	f, e := os.CreateTemp(dir, ".upload-")
	if e != nil {
		return 507
	}
	tmp := f.Name()
	defer os.Remove(tmp)
	h := sha256.New()
	n, e := io.Copy(io.MultiWriter(f, h), io.LimitReader(body, size+1))
	if e != nil || n != size || hex.EncodeToString(h.Sum(nil)) != sha {
		f.Close()
		return 422
	}
	e = f.Sync()
	if f.Close() != nil || e != nil {
		return 507
	}
	target := filepath.Join(dir, name)
	if place != "" {
		// A sidecar is not listed or accessible unless the audio file exists.
		if _, err := os.Stat(target); os.IsNotExist(err) {
			if err = os.WriteFile(tmp+".place", []byte(place), 0600); err != nil {
				return 507
			}
			defer os.Remove(tmp + ".place")
			if err = os.Link(tmp+".place", target+".place"); err != nil && !os.IsExist(err) {
				return 507
			}
		}
	}
	code := 201
	// link is atomic and never replaces an existing recording, even across replicas.
	if e = os.Link(tmp, target); os.IsExist(e) {
		code = 200
	} else if e != nil {
		return 507
	}
	if !matches(target, size, sha) {
		return 409
	}
	d, e := os.Open(dir)
	if e != nil {
		return 507
	}
	defer d.Close()
	if d.Sync() != nil {
		return 507
	}
	return code
}

func main() {
	der, e := base64.StdEncoding.DecodeString(os.Getenv("WATCH_PUBLIC_KEY"))
	if e != nil {
		log.Fatal("invalid public key")
	}
	pub, e := x509.ParsePKIXPublicKey(der)
	if e != nil {
		log.Fatal("missing or invalid public key")
	}
	key, ok := pub.(*ecdsa.PublicKey)
	if !ok || key.Curve != elliptic.P256() {
		log.Fatal("expected P-256")
	}
	const dir = "/data/audio"
	if e = os.MkdirAll(dir, 0700); e != nil {
		log.Fatal(e)
	}
	handler := receiver(dir, key)
	if raw := os.Getenv("WORKER_PUBLIC_KEY"); raw != "" {
		der, err := base64.StdEncoding.DecodeString(raw)
		if err != nil {
			log.Fatal("invalid worker key")
		}
		pub, err := x509.ParsePKIXPublicKey(der)
		reader, ok := pub.(ed25519.PublicKey)
		if err != nil || !ok {
			log.Fatal("invalid worker identity")
		}
		handler = withWorker(handler, dir, reader)
	}
	srv := http.Server{Addr: ":8080", Handler: handler, ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 4 * time.Minute, WriteTimeout: 5 * time.Minute, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 8192}
	log.Fatal(srv.ListenAndServe())
}
