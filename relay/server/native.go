package main

import (
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/pem"
	"fmt"
	"math/big"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Native deployment generates the identity with the same TLS implementation
// that loads it, rather than depending on the host's OpenSSL version.
func generateIdentity(dir string) error {
	token := make([]byte, 32)
	if _, err := rand.Read(token); err != nil {
		return err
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
		Subject: pkix.Name{CommonName: "WristGit private relay"},
		NotBefore: now.Add(-5*time.Minute), NotAfter: now.Add(825*24*time.Hour),
		BasicConstraintsValid: true,
		KeyUsage: x509.KeyUsageDigitalSignature | x509.KeyUsageKeyEncipherment,
		ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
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
	// Never replace any existing directory or identity.
	if err := os.Mkdir(dir, 0700); err != nil {
		return err
	}
	files := map[string][]byte{
		"token": []byte(hex.EncodeToString(token) + "\n"),
		"cert.pem": certPEM, "key.pem": keyPEM,
		"cert_sha256.txt": []byte(hex.EncodeToString(fp[:]) + "\n"),
	}
	for name, data := range files {
		if err := os.WriteFile(filepath.Join(dir, name), data, 0600); err != nil {
			return err
		}
	}
	_, _, err = loadIdentity(dir)
	return err
}

func loadIdentity(dir string) (string, tls.Certificate, error) {
	data, err := os.ReadFile(filepath.Join(dir, "token"))
	if err != nil {
		return "", tls.Certificate{}, fmt.Errorf("read relay token file: %w", err)
	}
	token := strings.TrimSpace(string(data))
	if !validToken(token) {
		return "", tls.Certificate{}, fmt.Errorf("invalid relay token file")
	}
	cert, err := tls.LoadX509KeyPair(filepath.Join(dir, "cert.pem"), filepath.Join(dir, "key.pem"))
	if err != nil {
		return "", tls.Certificate{}, fmt.Errorf("invalid relay TLS files: %w", err)
	}
	return token, cert, nil
}
