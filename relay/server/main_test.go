package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/rsa"
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/netip"
	"strings"
	"testing"
	"time"
)

var testToken = strings.Repeat("ab", 32)

type fakeResolver []netip.Addr

func (f fakeResolver) LookupNetIP(context.Context, string, string) ([]netip.Addr, error) {
	return f, nil
}

func connectRequest(authority, token string) string {
	return "CONNECT " + authority + " HTTP/1.1\r\nHost: " + authority + "\r\nProxy-Authorization: Bearer " + token + "\r\n\r\n"
}

func TestConnectValidation(t *testing.T) {
	valid := connectRequest("api.github.com:443", testToken)
	for _, tc := range []struct {
		input  string
		status int
	}{
		{valid, 200},
		{connectRequest("productionresultssa12.blob.core.windows.net:443", testToken), 200},
		{connectRequest("results-receiver.actions.githubusercontent.com:443", testToken), 200},
		{connectRequest("pipelines.actions.githubusercontent.com:443", testToken), 200},
		{connectRequest("objects.githubusercontent.com:443", testToken), 200},
		{connectRequest("avatars.githubusercontent.com:443", testToken), 200},
		{connectRequest("release-assets.githubusercontent.com:443", testToken), 200},
		{connectRequest("raw.githubusercontent.com:443", testToken), 200},
		{connectRequest("codeload.github.com:443", testToken), 200},
		{connectRequest("avatars.githubusercontent.com:443", "wrong"), 407},
		{connectRequest("release-assets.githubusercontent.com:80", testToken), 403},
		{connectRequest("release-assets.githubusercontent.com.evil.org:443", testToken), 403},
		{connectRequest("productionresultssa12.blob.core.windows.net:443", "wrong"), 407},
		{connectRequest("other.blob.core.windows.net:443", testToken), 403},
		{connectRequest("productionresultssa12.blob.core.windows.net:80", testToken), 403},
		{connectRequest("productionresultssa1.blob.core.windows.net.example.org:443", testToken), 403},
		{connectRequest("evil.actions.githubusercontent.com:443", testToken), 403},
		{connectRequest("github.com:443", testToken), 200},
		{connectRequest("api.github.com:80", testToken), 403},
		{connectRequest("evil.example:443", testToken), 403},
		{connectRequest("api.github.com.evil:443", testToken), 403},
		{connectRequest("127.0.0.1:443", testToken), 403},
		{connectRequest("api.github.com:443", "wrong"), 407},
		{"GET / HTTP/1.1\r\n\r\n", 405},
		{strings.Replace(valid, "Host: api.github.com:443", "Host: evil.example:443", 1), 400},
		{strings.Replace(valid, "\r\n\r\n", "\r\nContent-Length: 1\r\n\r\n", 1), 400},
		{strings.Replace(valid, "\r\n\r\n", "\r\nTransfer-Encoding: chunked\r\n\r\n", 1), 400},
		{strings.Replace(valid, "\r\n\r\n", "\r\nProxy-Authorization: Bearer "+testToken+"\r\n\r\n", 1), 400},
		{strings.Replace(valid, "\r\n\r\n", "\r\nX-Test: "+strings.Repeat("x", maxHeaders)+"\r\n\r\n", 1), 400},
	} {
		_, got := readConnect(bufio.NewReaderSize(strings.NewReader(tc.input), maxHeaders), testToken)
		if got != tc.status {
			t.Errorf("expected status %d; got %d", tc.status, got)
		}
	}
}

func TestPublicAddressValidation(t *testing.T) {
	for _, s := range []string{"127.0.0.1", "10.0.0.1", "100.64.2.1", "169.254.169.254", "192.168.0.1", "172.16.0.1", "192.0.2.1", "198.18.1.1", "198.51.100.1", "203.0.113.1", "224.0.0.1", "240.0.0.1", "::1", "fc00::1", "fe80::1", "::ffff:10.0.0.1", "2001:db8::1", "64:ff9b::7f00:1"} {
		if publicIP(netip.MustParseAddr(s)) {
			t.Errorf("accepted forbidden address %s", s)
		}
	}
	for _, s := range []string{"140.82.112.5", "2606:50c0:8000::153", "::ffff:140.82.112.5"} {
		if !publicIP(netip.MustParseAddr(s)) {
			t.Errorf("rejected public address %s", s)
		}
	}
	r := relay{resolve: fakeResolver{netip.MustParseAddr("140.82.112.5"), netip.MustParseAddr("127.0.0.1")},
		dial: func(context.Context, string, string) (net.Conn, error) {
			t.Fatal("dialed mixed DNS response")
			return nil, nil
		}}
	if _, err := r.connect(context.Background(), "api.github.com"); err == nil {
		t.Fatal("mixed DNS was accepted")
	}
}

func TestIPLimiterLimitsPerIPConcurrency(t *testing.T) {
	l := newIPLimiter(2)
	for i := 0; i < 2; i++ {
		if !l.allow("192.0.2.1") {
			t.Fatalf("connection %d was rejected", i)
		}
	}
	if l.allow("192.0.2.1") {
		t.Fatal("connection over per-IP concurrency limit was accepted")
	}
	if !l.allow("192.0.2.2") {
		t.Fatal("another IP was rejected")
	}
	l.release("192.0.2.1")
	if !l.allow("192.0.2.1") {
		t.Fatal("released slot was not reusable")
	}
}

func TestIPLimiterHasNoGlobalCap(t *testing.T) {
	l := newIPLimiter(2)
	for i := 0; i < 20; i++ {
		ip := fmt.Sprintf("192.0.2.%d", i+1)
		for j := 0; j < 2; j++ {
			if !l.allow(ip) {
				t.Fatalf("IP %s connection %d was rejected", ip, j)
			}
		}
	}
}

func TestClientIP(t *testing.T) {
	if got := clientIP(&net.TCPAddr{IP: net.ParseIP("2001:db8::1"), Port: 443}); got != "2001:db8::1" {
		t.Fatalf("IPv6 client IP = %q", got)
	}
	if got := clientIP(&net.TCPAddr{IP: net.ParseIP("192.0.2.1"), Port: 443}); got != "192.0.2.1" {
		t.Fatalf("IPv4 client IP = %q", got)
	}
}

func localTLS(t *testing.T) (tls.Certificate, *x509.CertPool) {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	template := &x509.Certificate{SerialNumber: big.NewInt(1), DNSNames: []string{"localhost"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	encodedCert := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	encodedKey := pem.EncodeToMemory(&pem.Block{Type: "RSA PRIVATE KEY", Bytes: x509.MarshalPKCS1PrivateKey(key)})
	cert, err := tls.X509KeyPair(encodedCert, encodedKey)
	if err != nil {
		t.Fatal(err)
	}
	roots := x509.NewCertPool()
	roots.AppendCertsFromPEM(encodedCert)
	return cert, roots
}

func TestTLSConnectTunnel(t *testing.T) {
	cert, roots := localTLS(t)
	listener, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12})
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	dialed := make(chan string, 1)
	r := relay{token: testToken, resolve: fakeResolver{netip.MustParseAddr("140.82.112.5")},
		dial: func(_ context.Context, network, address string) (net.Conn, error) {
			dialed <- network + " " + address
			a, b := net.Pipe()
			go func() {
				defer b.Close()
				payload := make([]byte, 5)
				if _, err := io.ReadFull(b, payload); err == nil {
					_, _ = b.Write(payload)
				}
			}()
			return a, nil
		}}
	done := make(chan struct{})
	go func() {
		defer close(done)
		client, err := listener.Accept()
		if err == nil {
			r.serve(client)
		}
	}()
	client, err := tls.Dial("tcp", listener.Addr().String(), &tls.Config{ServerName: "localhost", RootCAs: roots, MinVersion: tls.VersionTLS12})
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	client.SetDeadline(time.Now().Add(5 * time.Second))
	// Pipelined opaque data must be relayed intact after CONNECT response.
	if _, err := io.WriteString(client, connectRequest("api.github.com:443", testToken)+"hello"); err != nil {
		t.Fatal(err)
	}
	reader := bufio.NewReader(client)
	for _, want := range []string{"HTTP/1.1 200 Connection Established\r\n", "\r\n"} {
		got, err := reader.ReadString('\n')
		if err != nil || got != want {
			t.Fatalf("response: %q %v", got, err)
		}
	}
	got := make([]byte, 5)
	if _, err := io.ReadFull(reader, got); err != nil || string(got) != "hello" {
		t.Fatalf("tunnel echo failed: %q %v", got, err)
	}
	if got := <-dialed; got != "tcp 140.82.112.5:443" {
		t.Fatalf("dial %q", got)
	}
	client.Close()
	select {
	case <-done:
	case <-time.After(time.Second):
		t.Fatal("tunnel did not terminate")
	}
}
