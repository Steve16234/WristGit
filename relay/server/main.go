package main

import (
	"bufio"
	"context"
	"crypto/subtle"
	"crypto/tls"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/netip"
	"os"
	"os/signal"
	"regexp"
	"strings"
	"sync"
	"syscall"
	"time"
)

const (
	maxHeaders       = 8192
	handshakeTimeout = 10 * time.Second
	upstreamTimeout  = 10 * time.Second
	idleTimeout      = 60 * time.Second
	tunnelLifetime   = 30 * time.Minute

	// The shared relay token can be extracted from the APK. Bound each client IP
	// to a small number of simultaneous tunnels; there is no global or rate cap.
	perIPConnections = 6
)

type resolver interface {
	LookupNetIP(context.Context, string, string) ([]netip.Addr, error)
}

type relay struct {
	token   string
	resolve resolver
	dial    func(context.Context, string, string) (net.Conn, error)
}

type ipLimiter struct {
	mu     sync.Mutex
	active map[string]int
	perIP  int
}

func newIPLimiter(perIP int) *ipLimiter {
	return &ipLimiter{active: make(map[string]int), perIP: perIP}
}

func (l *ipLimiter) allow(ip string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.active[ip] >= l.perIP {
		return false
	}
	l.active[ip]++
	return true
}

func (l *ipLimiter) release(ip string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.active[ip] > 1 {
		l.active[ip]--
		return
	}
	delete(l.active, ip)
}

func clientIP(addr net.Addr) string {
	if tcp, ok := addr.(*net.TCPAddr); ok && tcp != nil {
		return tcp.IP.String()
	}
	host, _, err := net.SplitHostPort(addr.String())
	if err == nil {
		return host
	}
	return addr.String()
}

func validToken(token string) bool {
	if len(token) != 64 || token != strings.ToLower(token) {
		return false
	}
	_, err := hex.DecodeString(token)
	return err == nil
}

// Only Actions result accounts are allowed, never arbitrary Azure storage tenants.
var logBlob = regexp.MustCompile("^productionresultssa[0-9]{1,5}[.]blob[.]core[.]windows[.]net$")

func allowedHost(authority string) string {
	host, ok := strings.CutSuffix(authority, ":443")
	if !ok {
		return ""
	}
	switch host {
	case "api.github.com", "github.com", "objects.githubusercontent.com",
		"avatars.githubusercontent.com", "release-assets.githubusercontent.com",
		"raw.githubusercontent.com", "codeload.github.com",
		"user-images.githubusercontent.com", "private-user-images.githubusercontent.com",
		"camo.githubusercontent.com", "media.githubusercontent.com",
		"results-receiver.actions.githubusercontent.com", "pipelines.actions.githubusercontent.com":
		return host
	}
	if logBlob.MatchString(host) {
		return host
	}
	return ""
}

// Global unicast alone includes several non-public/special-purpose ranges.
var forbidden = []netip.Prefix{
	netip.MustParsePrefix("0.0.0.0/8"),
	netip.MustParsePrefix("100.64.0.0/10"),
	netip.MustParsePrefix("192.0.0.0/24"),
	netip.MustParsePrefix("192.0.2.0/24"),
	netip.MustParsePrefix("192.88.99.0/24"),
	netip.MustParsePrefix("198.18.0.0/15"),
	netip.MustParsePrefix("198.51.100.0/24"),
	netip.MustParsePrefix("203.0.113.0/24"),
	netip.MustParsePrefix("240.0.0.0/4"),
	netip.MustParsePrefix("64:ff9b::/96"),
	netip.MustParsePrefix("64:ff9b:1::/48"),
	netip.MustParsePrefix("2001::/23"),
	netip.MustParsePrefix("2001:db8::/32"),
	netip.MustParsePrefix("2002::/16"),
	netip.MustParsePrefix("3fff::/20"),
}

func publicIP(addr netip.Addr) bool {
	addr = addr.Unmap()
	if !addr.IsGlobalUnicast() || addr.IsPrivate() || addr.Zone() != "" {
		return false
	}
	// IPv6 global assignments are within 2000::/3.
	if addr.Is6() && !netip.MustParsePrefix("2000::/3").Contains(addr) {
		return false
	}
	for _, prefix := range forbidden {
		if prefix.Contains(addr) {
			return false
		}
	}
	return true
}

func (r relay) connect(ctx context.Context, host string) (net.Conn, error) {
	ips, err := r.resolve.LookupNetIP(ctx, "ip", host)
	if err != nil || len(ips) == 0 {
		return nil, errors.New("resolution failed")
	}
	// Reject mixed public/private responses too, rather than guessing.
	for _, ip := range ips {
		if !publicIP(ip) {
			return nil, errors.New("non-public destination")
		}
	}
	for _, ip := range ips {
		conn, err := r.dial(ctx, "tcp", net.JoinHostPort(ip.Unmap().String(), "443"))
		if err == nil {
			return conn, nil
		}
		if ctx.Err() != nil {
			break
		}
	}
	return nil, errors.New("upstream unavailable")
}

// Parse a bounded HTTP/1.1 CONNECT header without consuming any tunnel bytes
// already buffered by the client. Never accept a request body.
func readConnect(reader *bufio.Reader, token string) (string, int) {
	remaining := maxHeaders
	readLine := func() (string, bool) {
		line, err := reader.ReadSlice('\n')
		remaining -= len(line)
		if err != nil || remaining < 0 || len(line) < 2 || line[len(line)-2] != '\r' {
			return "", false
		}
		return string(line[:len(line)-2]), true
	}
	first, ok := readLine()
	if !ok {
		return "", 400
	}
	parts := strings.Split(first, " ")
	if len(parts) != 3 || parts[0] != "CONNECT" || parts[2] != "HTTP/1.1" {
		return "", 405
	}
	host := allowedHost(parts[1])
	if host == "" {
		return "", 403
	}
	authorized := false
	seenAuth, seenHost := false, false
	for {
		line, ok := readLine()
		if !ok {
			return "", 400
		}
		if line == "" {
			break
		}
		name, value, ok := strings.Cut(line, ":")
		if !ok || name == "" || strings.ContainsAny(name, " \t") {
			return "", 400
		}
		value = strings.TrimSpace(value)
		switch strings.ToLower(name) {
		case "proxy-authorization":
			if seenAuth {
				return "", 400
			}
			seenAuth = true
			authorized = subtle.ConstantTimeCompare([]byte(value), []byte("Bearer "+token)) == 1
		case "host":
			if seenHost || value != parts[1] {
				return "", 400
			}
			seenHost = true
		case "transfer-encoding", "content-length":
			return "", 400
		}
	}
	if !authorized {
		return "", 407
	}
	return host, 200
}

func reply(conn net.Conn, code int) error {
	status := map[int]string{
		200: "Connection Established", 400: "Bad Request", 403: "Forbidden",
		405: "Method Not Allowed", 407: "Proxy Authentication Required", 502: "Bad Gateway",
	}
	if code == 200 {
		_, err := io.WriteString(conn, "HTTP/1.1 200 Connection Established\r\n\r\n")
		return err
	}
	extra := ""
	if code == 407 {
		extra = "Proxy-Authenticate: Bearer\r\n"
	}
	_, err := fmt.Fprintf(conn, "HTTP/1.1 %d %s\r\n%sConnection: close\r\nContent-Length: 0\r\n\r\n", code, status[code], extra)
	return err
}

// All I/O has a deadline, including writes to peers that stop reading.
// Each tunnel is also capped at a fixed lifetime.
func pump(dst net.Conn, src net.Conn, reader io.Reader, end time.Time) {
	buf := make([]byte, 32*1024)
	deadline := func() time.Time {
		d := time.Now().Add(idleTimeout)
		if d.After(end) {
			return end
		}
		return d
	}
	for time.Now().Before(end) {
		if src.SetReadDeadline(deadline()) != nil {
			return
		}
		n, err := reader.Read(buf)
		if n > 0 {
			if dst.SetWriteDeadline(deadline()) != nil {
				return
			}
			if written, werr := dst.Write(buf[:n]); werr != nil || written != n {
				return
			}
		}
		if err != nil {
			return
		}
	}
}

func (r relay) serve(client net.Conn) {
	defer client.Close()
	client.SetDeadline(time.Now().Add(handshakeTimeout))
	reader := bufio.NewReaderSize(client, maxHeaders)
	host, status := readConnect(reader, r.token)
	if status != 200 {
		_ = reply(client, status)
		return
	}

	ctx, cancel := context.WithTimeout(context.Background(), upstreamTimeout)
	upstream, err := r.connect(ctx, host)
	cancel()
	client.SetWriteDeadline(time.Now().Add(handshakeTimeout))
	if err != nil {
		_ = reply(client, 502)
		return
	}
	defer upstream.Close()
	if reply(client, 200) != nil {
		return
	}
	client.SetDeadline(time.Time{})

	end := time.Now().Add(tunnelLifetime)
	var wg sync.WaitGroup
	wg.Add(2)
	copyOne := func(dst, src net.Conn, input io.Reader) {
		defer wg.Done()
		pump(dst, src, input, end)
		// Closing both directions unblocks the other pump. GitHub TLS
		// provides its own orderly close; no intercepted plaintext.
		client.Close()
		upstream.Close()
	}
	go copyOne(upstream, client, reader)
	go copyOne(client, upstream, upstream)
	wg.Wait()
}

func main() {
	dir, address := "/run/wristgit-relay", ":8443"
	if len(os.Args) > 1 {
		switch os.Args[1] {
		case "--init-native-credentials":
			if len(os.Args) != 3 {
				log.Fatal("usage: relay --init-native-credentials DIR")
			}
			if err := generateIdentity(os.Args[2]); err != nil {
				log.Fatalf("create relay identity: %v", err)
			}
			log.Print("generated and validated relay identity")
			return
		case "--init-update-cert":
			if len(os.Args) != 4 {
				log.Fatal("usage: relay --init-update-cert DIR IP")
			}
			if err := initUpdateCertificate(os.Args[2], os.Args[3]); err != nil {
				log.Fatalf("create update certificate: %v", err)
			}
			log.Print("generated update certificate")
			return
		case "--native", "--check-native":
			if len(os.Args) != 2 {
				log.Fatal("unexpected native argument")
			}
			dir, address = "/etc/wristgit-relay", ":14312"
		default:
			log.Fatal("unknown command")
		}
	}
	token, cert, err := loadIdentity(dir)
	if err != nil {
		log.Fatal(err)
	}
	if len(os.Args) == 2 && os.Args[1] == "--check-native" {
		log.Print("relay token and TLS certificate verified")
		return
	}
	config := &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12}
	listener, err := tls.Listen("tcp", address, config)
	if err != nil {
		log.Fatal("relay listen failed")
	}
	defer listener.Close()
	if len(os.Args) == 2 && os.Args[1] == "--native" {
		startUpdateServer(dir, token)
	}
	relay := relay{token: token, resolve: net.DefaultResolver, dial: (&net.Dialer{}).DialContext}
	limiter := newIPLimiter(perIPConnections)
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() { <-ctx.Done(); listener.Close() }()
	log.Print("WristGit relay listening")
	for {
		conn, err := listener.Accept()
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			log.Fatal("relay accept failed")
		}
		ip := clientIP(conn.RemoteAddr())
		if !limiter.allow(ip) {
			conn.Close()
			continue
		}
		go func() {
			defer limiter.release(ip)
			relay.serve(conn)
		}()
	}
}
