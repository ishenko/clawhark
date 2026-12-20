package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

const sample = "chunk_2026-12-20_10-21-22_456.m4a"

func testKey(t *testing.T) *ecdsa.PrivateKey {
	t.Helper()
	k, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if e != nil {
		t.Fatal(e)
	}
	return k
}
func put(k *ecdsa.PrivateKey, name, body string) *http.Request {
	r := httptest.NewRequest("PUT", "/v1/audio/"+name, strings.NewReader(body))
	checksum := fmt.Sprintf("%x", sha256.Sum256([]byte(body)))
	msg := fmt.Sprintf("clawhark-v1\n%s\n%d\n%s", name, len(body), checksum)
	digest := sha256.Sum256([]byte(msg))
	sign, err := ecdsa.SignASN1(rand.Reader, k, digest[:])
	if err != nil {
		panic(err)
	}
	r.Header.Set("X-SHA256", checksum)
	r.Header.Set("X-Signature", base64.StdEncoding.EncodeToString(sign))
	return r
}
func TestStore(t *testing.T) {
	dir := t.TempDir()
	k := testKey(t)
	h := receiver(dir, &k.PublicKey)
	for _, name := range []string{sample, "chunk_2026-12-20_10-21-22_capture_1.wav", "chunk_2026-12-20_10-21-22_321_final_4.wav"} {
		for i, body := range []string{"original", "original", "conflict"} {
			w := httptest.NewRecorder()
			r := put(k, name, body)
			h.ServeHTTP(w, r)
			if w.Code != []int{201, 200, 409}[i] {
				t.Fatalf("%s %d", name, w.Code)
			}
			if i < 2 && w.Body.String() != fmt.Sprintf("stored %s %d %s", name, len(body), r.Header.Get("X-SHA256")) {
				t.Fatal("invalid receipt")
			}
			data, err := os.ReadFile(filepath.Join(dir, name))
			if err != nil || string(data) != "original" {
				t.Fatal("lost original")
			}
		}
	}
}
func TestReject(t *testing.T) {
	dir := t.TempDir()
	k := testKey(t)
	h := receiver(dir, &k.PublicKey)
	bad := put(k, sample, "data")
	bad.Body = put(k, sample, "else").Body
	big := put(k, sample, "data")
	big.ContentLength = 65 << 20
	unsigned := put(k, sample, "data")
	unsigned.Header.Del("X-Signature")
	get := put(k, sample, "data")
	get.Method = "GET"
	for _, r := range []*http.Request{bad, big, unsigned, get, put(k, "../escape", "data"), put(k, sample, ""), put(testKey(t), sample, "data")} {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code < 400 {
			t.Fatalf("accepted %v", r.URL)
		}
	}
	if files, _ := os.ReadDir(dir); len(files) > 0 {
		t.Fatal("leftover data")
	}
}
func TestConcurrentWrites(t *testing.T) {
	dir := t.TempDir()
	k := testKey(t)
	h := receiver(dir, &k.PublicKey)
	var wg sync.WaitGroup
	for i := range 2 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			w := httptest.NewRecorder()
			h.ServeHTTP(w, put(k, sample, fmt.Sprint(i)))
			if w.Code != 201 && w.Code != 409 {
				t.Errorf("status %d", w.Code)
			}
		}()
	}
	wg.Wait()
	if files, _ := os.ReadDir(dir); len(files) != 1 {
		t.Fatal("not atomic")
	}
}
