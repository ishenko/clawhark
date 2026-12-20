package main

import (
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"fmt"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestPrivatePull(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, sample), []byte("sample"), 0600); err != nil {
		t.Fatal(err)
	}
	pub, priv, _ := ed25519.GenerateKey(rand.Reader)
	h := withWorker(receiver(dir, &testKey(t).PublicKey), dir, pub)
	call := func(name, nonce string, age int, sign bool) *httptest.ResponseRecorder {
		body := fmt.Sprintf("%d\n%032x\n%s", time.Now().Unix()-int64(age), nonce, name)
		req := httptest.NewRequest("POST", "/v1/worker", strings.NewReader(body))
		if sign {
			req.Header.Set("X-Signature", base64.StdEncoding.EncodeToString(ed25519.Sign(priv, []byte(body))))
		}
		w := httptest.NewRecorder()
		h.ServeHTTP(w, req)
		return w
	}
	if call(sample, "a", 0, false).Code < 400 || call(sample, "b", 200, true).Code < 400 {
		t.Fatal("untrusted request")
	}
	if w := call("list", "c", 0, true); w.Code != 200 || !strings.Contains(w.Body.String(), sample) {
		t.Fatal("no manifest")
	}
	if w := call(sample, "d", 0, true); w.Code != 200 || w.Body.String() != "sample" {
		t.Fatal("missing audio")
	}
	if call(sample, "d", 0, true).Code < 400 || call("../escape", "e", 0, true).Code < 400 {
		t.Fatal("unexpected access")
	}
}
func TestPlaceValidation(t *testing.T) {
	for _, s := range []string{"NaN,10,20,3", "55.8,181,3,100", "55.8,34,2,1000", "55.8,34,620000,10", "1,4,-1,50", "1,2,3,4\n"} {
		if validPlace(s) {
			t.Fatal("bad sample", s)
		}
	}
	if !validPlace("55.812,37.001,60000,150") {
		t.Fatal("valid sample")
	}
}

func TestTimedSamples(t *testing.T) {
	if !validPlace("0,55.123,37.123,10000,110;307,55.122,37.124,5000,135") {
		t.Fatal("valid signed timeline")
	}
	for _, bad := range []string{"-1,1,1,4,50", "4000,1,1,4,50", "0,1,1,4,1;2,1,1,4,1", "1,1,1,4,1;"} {
		if validPlace(bad) {
			t.Fatal("unexpected timeline")
		}
	}
}

func TestSignedFixAndReader(t *testing.T) {
	dir := t.TempDir()
	k := testKey(t)
	pub, priv, _ := ed25519.GenerateKey(rand.Reader)
	h := withWorker(receiver(dir, &k.PublicKey), dir, pub)
	place := "0,55.123,37.123,10000,110"
	r := put(k, sample, "data")
	r.Header.Set("X-Place", place)
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 401 {
		t.Fatal("unsigned location accepted")
	}
	r = put(k, sample, "data")
	r.Header.Set("X-Place", place)
	msg := fmt.Sprintf("clawhark-v1\n%s\n4\n%s\n%s", sample, r.Header.Get("X-SHA256"), place)
	digest := sha256.Sum256([]byte(msg))
	signature, _ := ecdsa.SignASN1(rand.Reader, k, digest[:])
	r.Header.Set("X-Signature", base64.StdEncoding.EncodeToString(signature))
	w = httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 201 {
		t.Fatal(w.Code)
	}
	body := fmt.Sprintf("%d\n%032x\n%s", time.Now().Unix(), 99, sample)
	read := httptest.NewRequest("POST", "/v1/worker", strings.NewReader(body))
	read.Header.Set("X-Signature", base64.StdEncoding.EncodeToString(ed25519.Sign(priv, []byte(body))))
	w = httptest.NewRecorder()
	h.ServeHTTP(w, read)
	if w.Code != 200 || w.Header().Get("X-Place") != place {
		t.Fatal("missing fix")
	}
}
