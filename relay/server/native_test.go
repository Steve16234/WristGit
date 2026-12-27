package main

import (
	"crypto/sha256"
	"encoding/hex"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestGenerateNativeIdentity(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "secrets")
	if err := generateIdentity(dir); err != nil {
		t.Fatal(err)
	}
	token, cert, err := loadIdentity(dir)
	if err != nil || !validToken(token) || len(cert.Certificate) != 1 {
		t.Fatalf("generated identity rejected: %v", err)
	}
	pin, err := os.ReadFile(filepath.Join(dir, "cert_sha256.txt"))
	if err != nil {
		t.Fatal(err)
	}
	fp := sha256.Sum256(cert.Certificate[0])
	if strings.TrimSpace(string(pin)) != hex.EncodeToString(fp[:]) {
		t.Fatal("certificate pin mismatch")
	}
	if err := generateIdentity(dir); err == nil {
		t.Fatal("existing credentials must not be overwritten")
	}
	if err := os.WriteFile(filepath.Join(dir, "key.pem"), []byte("bad key"), 0600); err != nil {
		t.Fatal(err)
	}
	if _, _, err := loadIdentity(dir); err == nil {
		t.Fatal("invalid private key accepted")
	}
}
