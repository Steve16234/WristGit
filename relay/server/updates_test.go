package main

import (
	"bytes"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func apkBody(size int) []byte {
	body := make([]byte, size)
	copy(body, []byte("PK\x03\x04"))
	for i := 4; i < size; i++ {
		body[i] = byte(i)
	}
	return body
}

func TestUpdateHandlerRejectsUnauthorizedUploads(t *testing.T) {
	dir := t.TempDir()
	handler := updateHandler(dir, testToken)
	for _, header := range []string{"", "Bearer", "Bearer wrong", "Basic " + testToken, "bearer " + testToken} {
		req := httptest.NewRequest(http.MethodPut, "/update/WristGit-1.0.0.apk", bytes.NewReader(apkBody(updateMinBytes)))
		if header != "" {
			req.Header.Set("Authorization", header)
		}
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		if rec.Code != http.StatusUnauthorized {
			t.Fatalf("header %q: got %d", header, rec.Code)
		}
	}
	if entries, _ := os.ReadDir(dir); len(entries) != 0 {
		t.Fatalf("unexpected files: %v", entries)
	}
}

func TestUpdateHandlerStoresAndServesApk(t *testing.T) {
	dir := t.TempDir()
	handler := updateHandler(dir, testToken)
	body := apkBody(updateMinBytes + 100)
	req := httptest.NewRequest(http.MethodPut, "/update/WristGit-0.5.0.apk", bytes.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+testToken)
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusCreated {
		t.Fatalf("put: %d %s", rec.Code, rec.Body.String())
	}
	if sum := strings.TrimSpace(rec.Body.String()); len(sum) != 64 {
		t.Fatalf("sha: %q", sum)
	}
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/update/WristGit-0.5.0.apk", nil))
	if rec.Code != http.StatusOK || rec.Body.Len() != len(body) {
		t.Fatalf("get: %d %d", rec.Code, rec.Body.Len())
	}
	if ct := rec.Header().Get("Content-Type"); ct != "application/vnd.android.package-archive" {
		t.Fatalf("content type: %q", ct)
	}
	if !bytes.Equal(rec.Body.Bytes(), body) {
		t.Fatal("served bytes differ")
	}
	// Replacing a published version keeps the newer upload.
	newer := apkBody(updateMinBytes + 1)
	req = httptest.NewRequest(http.MethodPut, "/update/WristGit-0.5.0.apk", bytes.NewReader(newer))
	req.Header.Set("Authorization", "Bearer "+testToken)
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, req)
	if rec.Code != http.StatusCreated {
		t.Fatalf("replace: %d %s", rec.Code, rec.Body.String())
	}
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/update/WristGit-0.5.0.apk", nil))
	if rec.Code != http.StatusOK || rec.Body.Len() != len(newer) {
		t.Fatalf("replaced get: %d %d", rec.Code, rec.Body.Len())
	}
}

func TestUpdateHandlerRejectsBadNamesAndBodies(t *testing.T) {
	dir := t.TempDir()
	handler := updateHandler(dir, testToken)
	for _, path := range []string{"/update/other.apk", "/update/WristGit-1.0.0.txt",
		"/update/../etc/passwd", "/update/WristGit-1.0.0.apk/extra", "/WristGit-1.0.0.apk",
		"/update/WristGit-1.0.0.apk%2F..%2Fx"} {
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
		if rec.Code != http.StatusNotFound {
			t.Fatalf("%s: got %d", path, rec.Code)
		}
	}
	upload := func(body []byte) int {
		req := httptest.NewRequest(http.MethodPut, "/update/WristGit-1.0.0.apk", bytes.NewReader(body))
		req.Header.Set("Authorization", "Bearer "+testToken)
		rec := httptest.NewRecorder()
		handler.ServeHTTP(rec, req)
		return rec.Code
	}
	if code := upload(apkBody(100)); code != http.StatusBadRequest {
		t.Fatalf("small upload: %d", code)
	}
	if code := upload(bytes.Repeat([]byte("x"), updateMinBytes+10)); code != http.StatusBadRequest {
		t.Fatalf("non-apk upload: %d", code)
	}
	rec := httptest.NewRecorder()
	handler.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/update/WristGit-9.9.9.apk", nil))
	if rec.Code != http.StatusNotFound {
		t.Fatalf("missing file: %d", rec.Code)
	}
	rec = httptest.NewRecorder()
	handler.ServeHTTP(rec, httptest.NewRequest(http.MethodDelete, "/update/WristGit-1.0.0.apk", nil))
	if rec.Code != http.StatusMethodNotAllowed {
		t.Fatalf("delete: %d", rec.Code)
	}
	if entries, _ := os.ReadDir(dir); len(entries) != 0 {
		t.Fatalf("unexpected files: %v", entries)
	}
}

func TestInitUpdateCertificateIsIdempotent(t *testing.T) {
	dir := t.TempDir()
	if err := initUpdateCertificate(dir, "203.0.113.5"); err != nil {
		t.Fatal(err)
	}
	for _, name := range []string{"update-cert.pem", "update-key.pem", "update_cert_sha256.txt"} {
		if _, err := os.Stat(filepath.Join(dir, name)); err != nil {
			t.Fatal(err)
		}
	}
	before, err := os.ReadFile(filepath.Join(dir, "update-cert.pem"))
	if err != nil {
		t.Fatal(err)
	}
	if err := initUpdateCertificate(dir, "203.0.113.5"); err != nil {
		t.Fatal(err)
	}
	after, err := os.ReadFile(filepath.Join(dir, "update-cert.pem"))
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(before, after) {
		t.Fatal("existing update certificate was replaced")
	}
	if err := initUpdateCertificate(dir, "not-an-ip"); err == nil {
		t.Fatal("expected an error for an invalid IP")
	}
}
