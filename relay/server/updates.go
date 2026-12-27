package main

import (
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/pem"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

const (
	updateAddress  = ":14313"
	updateDir      = "/var/lib/wristgit-relay/updates"
	updateMinBytes = 10 << 10
	updateMaxBytes = 128 << 20
)

// Only release APKs published by CI can be stored or served; no other file names are accepted.
var updateName = regexp.MustCompile(`^WristGit-[0-9A-Za-z][0-9A-Za-z._-]{0,63}[.]apk$`)

// updateHandler serves release APKs uploaded by CI. Reading is public because the
// same APK is published on GitHub; writing requires the relay access token.
func updateHandler(dir, token string) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		name, ok := strings.CutPrefix(r.URL.Path, "/update/")
		if !ok || !updateName.MatchString(name) {
			http.NotFound(w, r)
			return
		}
		switch r.Method {
		case http.MethodGet, http.MethodHead:
			w.Header().Set("Content-Type", "application/vnd.android.package-archive")
			w.Header().Set("Cache-Control", "no-store")
			http.ServeFile(w, r, filepath.Join(dir, name))
		case http.MethodPut:
			if !updateAuthorized(r.Header.Get("Authorization"), token) {
				w.Header().Set("WWW-Authenticate", `Bearer realm="wristgit-update"`)
				http.Error(w, "unauthorized", http.StatusUnauthorized)
				return
			}
			receiveUpdate(w, r, dir, name)
		default:
			w.Header().Set("Allow", "GET, HEAD, PUT")
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		}
	})
}

func updateAuthorized(header, token string) bool {
	given, ok := strings.CutPrefix(header, "Bearer ")
	if !ok || token == "" {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(strings.TrimSpace(given)), []byte(token)) == 1
}

func receiveUpdate(w http.ResponseWriter, r *http.Request, dir, name string) {
	if r.ContentLength < 0 {
		http.Error(w, "length required", http.StatusLengthRequired)
		return
	}
	if r.ContentLength < updateMinBytes {
		http.Error(w, "too small", http.StatusBadRequest)
		return
	}
	if r.ContentLength > updateMaxBytes {
		http.Error(w, "too large", http.StatusRequestEntityTooLarge)
		return
	}
	if err := os.MkdirAll(dir, 0750); err != nil {
		http.Error(w, "storage unavailable", http.StatusInternalServerError)
		return
	}
	temp, err := os.CreateTemp(dir, ".upload-*")
	if err != nil {
		http.Error(w, "storage unavailable", http.StatusInternalServerError)
		return
	}
	tempName := temp.Name()
	fail := func(code int, text string) {
		temp.Close()
		os.Remove(tempName)
		http.Error(w, text, code)
	}
	digest := sha256.New()
	written, err := io.Copy(io.MultiWriter(temp, digest), io.LimitReader(r.Body, updateMaxBytes+1))
	if err != nil {
		fail(http.StatusBadRequest, "upload failed")
		return
	}
	if written != r.ContentLength || written > updateMaxBytes {
		fail(http.StatusBadRequest, "size mismatch")
		return
	}
	var magic [4]byte
	if _, err := temp.ReadAt(magic[:], 0); err != nil || string(magic[:]) != "PK\x03\x04" {
		fail(http.StatusBadRequest, "not an apk")
		return
	}
	if err := temp.Sync(); err != nil {
		fail(http.StatusInternalServerError, "storage unavailable")
		return
	}
	if err := temp.Close(); err != nil {
		os.Remove(tempName)
		http.Error(w, "storage unavailable", http.StatusInternalServerError)
		return
	}
	if err := os.Chmod(tempName, 0644); err != nil {
		os.Remove(tempName)
		http.Error(w, "storage unavailable", http.StatusInternalServerError)
		return
	}
	if err := os.Rename(tempName, filepath.Join(dir, name)); err != nil {
		os.Remove(tempName)
		http.Error(w, "storage unavailable", http.StatusInternalServerError)
		return
	}
	sum := hex.EncodeToString(digest.Sum(nil))
	w.Header().Set("X-Content-SHA256", sum)
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	w.WriteHeader(http.StatusCreated)
	fmt.Fprintln(w, sum)
}

// startUpdateServer serves CI-published release APKs on its own pinned TLS listener.
// A missing certificate or busy port only disables updates; the relay keeps serving.
func startUpdateServer(dir, token string) {
	cert, err := tls.LoadX509KeyPair(filepath.Join(dir, "update-cert.pem"), filepath.Join(dir, "update-key.pem"))
	if err != nil {
		log.Printf("update server disabled: %v", err)
		return
	}
	listener, err := tls.Listen("tcp", updateAddress, &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12})
	if err != nil {
		log.Printf("update server listen failed: %v", err)
		return
	}
	server := &http.Server{
		Handler:           updateHandler(updateDir, token),
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       60 * time.Second,
		WriteTimeout:      10 * time.Minute,
		IdleTimeout:       30 * time.Second,
		MaxHeaderBytes:    16 << 10,
	}
	go func() {
		if err := server.Serve(listener); err != nil && err != http.ErrServerClosed {
			log.Printf("update server stopped: %v", err)
		}
	}()
	log.Print("WristGit update server listening")
}

// initUpdateCertificate creates the pinned certificate of the update service once.
// The certificate names the server IP so CI can verify it as a trust anchor.
func initUpdateCertificate(dir, ip string) error {
	address := net.ParseIP(strings.TrimSpace(ip))
	if address == nil {
		return fmt.Errorf("invalid update server IP %q", ip)
	}
	certFile := filepath.Join(dir, "update-cert.pem")
	keyFile := filepath.Join(dir, "update-key.pem")
	if _, err := os.Stat(certFile); err == nil {
		if _, err := os.Stat(keyFile); err != nil {
			return fmt.Errorf("update certificate exists without its key")
		}
		return nil
	}
	key, err := rsa.GenerateKey(rand.Reader, 3072)
	if err != nil {
		return err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		return err
	}
	if serial.Sign() == 0 {
		serial.SetInt64(1)
	}
	now := time.Now()
	template := &x509.Certificate{
		SerialNumber: serial,
		Subject:      pkix.Name{CommonName: "WristGit update server"},
		NotBefore:    now.Add(-5 * time.Minute), NotAfter: now.Add(825 * 24 * time.Hour),
		BasicConstraintsValid: true, IsCA: true,
		KeyUsage:    x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment | x509.KeyUsageCertSign,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		IPAddresses: []net.IP{address},
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		return err
	}
	keyDER, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return err
	}
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	keyPEM := pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: keyDER})
	if _, err := tls.X509KeyPair(certPEM, keyPEM); err != nil {
		return fmt.Errorf("validate generated key pair: %w", err)
	}
	fp := sha256.Sum256(der)
	files := map[string]struct {
		data []byte
		mode os.FileMode
	}{
		"update-cert.pem":        {certPEM, 0640},
		"update-key.pem":         {keyPEM, 0640},
		"update_cert_sha256.txt": {[]byte(hex.EncodeToString(fp[:]) + "\n"), 0600},
	}
	for name, file := range files {
		if err := os.WriteFile(filepath.Join(dir, name), file.data, file.mode); err != nil {
			return err
		}
	}
	return nil
}
