package localproxy

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"io"
	"math/big"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/internal/fakeconnect"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const (
	testCACertFileName = "ca-cert.pem"
)

type testLocalAuthority struct {
	cert *x509.Certificate
	key  *ecdsa.PrivateKey
}

func newTestLocalAuthority(t *testing.T) testLocalAuthority {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate CA key: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "phone-router test local CA"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(48 * time.Hour),
		KeyUsage:              x509.KeyUsageCertSign | x509.KeyUsageCRLSign,
		BasicConstraintsValid: true,
		IsCA:                  true,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create CA certificate: %v", err)
	}
	cert, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatalf("parse CA certificate: %v", err)
	}
	return testLocalAuthority{cert: cert, key: key}
}

func (a testLocalAuthority) roots() *x509.CertPool {
	pool := x509.NewCertPool()
	pool.AddCert(a.cert)
	return pool
}

func (a testLocalAuthority) writeCA(t *testing.T, dir string) {
	t.Helper()
	certPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: a.cert.Raw})
	writeLocalCAFile(t, filepath.Join(dir, testCACertFileName), certPEM, 0o644)
}

func (a testLocalAuthority) writeLeaf(t *testing.T, dir, name string, mutate func(*x509.Certificate)) string {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate leaf key: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber:          big.NewInt(2),
		Subject:               pkix.Name{CommonName: name},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(time.Hour),
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
		DNSNames:              []string{name},
	}
	if mutate != nil {
		mutate(template)
	}
	der, err := x509.CreateCertificate(rand.Reader, template, a.cert, &key.PublicKey, a.key)
	if err != nil {
		t.Fatalf("create leaf certificate: %v", err)
	}
	keyDER, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		t.Fatalf("marshal leaf key: %v", err)
	}
	certPath := filepath.Join(dir, name+".cert.pem")
	keyPath := filepath.Join(dir, name+".key.pem")
	writeLocalCAFile(t, certPath, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0o644)
	writeLocalCAFile(t, keyPath, pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: keyDER}), 0o600)
	return keyPath
}

func writeLocalCAFile(t *testing.T, path string, data []byte, mode os.FileMode) {
	t.Helper()
	if err := os.WriteFile(path, data, mode); err != nil {
		t.Fatalf("write %s: %v", path, err)
	}
	if err := os.Chmod(path, mode); err != nil {
		t.Fatalf("chmod %s: %v", path, err)
	}
}

func dialTerminatedTLS(
	t *testing.T,
	proxyAddress string,
	roots *x509.CertPool,
	serverName string,
) *tls.Conn {
	t.Helper()
	connection, err := tls.DialWithDialer(
		&net.Dialer{Timeout: 2 * time.Second},
		"tcp",
		proxyAddress,
		&tls.Config{
			MinVersion: tls.VersionTLS12,
			ServerName: serverName,
			RootCAs:    roots,
		},
	)
	if err != nil {
		t.Fatalf("TLS dial local proxy: %v", err)
	}
	return connection
}

func TestTLSTerminationServesLocalCALeafAndForwardsDecryptedHTTP(t *testing.T) {
	authority := newTestLocalAuthority(t)
	certDir := t.TempDir()
	authority.writeCA(t, certDir)
	authority.writeLeaf(t, certDir, "herdr.dir", nil)
	var gotHost string
	var gotTarget string
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		gotHost = request.Host
		gotTarget = request.URL.RequestURI()
		io.WriteString(writer, "terminated-origin")
	}))
	t.Cleanup(upstream.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", upstream.URL),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:     ".dir",
		Services:   map[string]bool{"herdr": true},
		Resolver:   resolver,
		TLSCertDir: certDir,
	})
	connection := dialTerminatedTLS(t, proxyAddress, authority.roots(), "herdr.dir")
	defer connection.Close()
	if _, err := io.WriteString(connection,
		"GET /secure?x=1 HTTP/1.1\r\nHost: herdr.dir\r\nConnection: close\r\n\r\n"); err != nil {
		t.Fatalf("write TLS request: %v", err)
	}
	response, err := io.ReadAll(connection)
	if err != nil {
		t.Fatalf("read TLS response: %v", err)
	}
	if !strings.Contains(string(response), "terminated-origin") {
		t.Fatalf("response = %q, want terminated-origin", response)
	}
	if gotHost != "herdr.dir" {
		t.Errorf("upstream Host = %q, want herdr.dir", gotHost)
	}
	if gotTarget != "/secure?x=1" {
		t.Errorf("upstream target = %q, want /secure?x=1", gotTarget)
	}
	if services := resolver.callServices(); len(services) != 1 || services[0] != "herdr.dir" {
		t.Errorf("resolver calls = %v, want [herdr.dir]", services)
	}
}

func TestTLSTerminationForwardsDecryptedHTTPToHTTPSEndpointWithEndpointHostMode(t *testing.T) {
	authority := newTestLocalAuthority(t)
	certDir := t.TempDir()
	authority.writeCA(t, certDir)
	authority.writeLeaf(t, certDir, "demo.dir", nil)
	leaseCertificate, leaseRoots := testCertificate(t, []string{"lease.example.test"})
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen TLS endpoint: %v", err)
	}
	var mutex sync.Mutex
	var hosts []string
	var paths []string
	server := &http.Server{Handler: http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		mutex.Lock()
		hosts = append(hosts, request.Host)
		paths = append(paths, request.URL.RequestURI())
		mutex.Unlock()
		if request.Method == http.MethodHead {
			writer.WriteHeader(http.StatusNoContent)
			return
		}
		if request.Host != "lease.example.test" {
			http.Error(writer, "wrong endpoint host", http.StatusBadRequest)
			return
		}
		io.WriteString(writer, "decrypted-https-origin")
	})}
	tlsListener := tls.NewListener(listener, &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{leaseCertificate},
	})
	go server.Serve(tlsListener)
	t.Cleanup(func() {
		server.Close()
		listener.Close()
	})
	egressProxy, err := fakeconnect.New(func(target string) (net.Conn, error) {
		return net.Dial("tcp", listener.Addr().String())
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(egressProxy.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"demo.dir": healthyLookup("demo.dir", "https://lease.example.test"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:               ".dir",
		Services:             map[string]bool{"demo": true},
		Resolver:             resolver,
		RootCAs:              leaseRoots,
		EgressProxy:          "http://" + egressProxy.Listener.Addr().String(),
		EndpointHostServices: map[string]bool{"demo": true},
		TLSCertDir:           certDir,
	})
	connection := dialTerminatedTLS(t, proxyAddress, authority.roots(), "demo.dir")
	defer connection.Close()
	if _, err := io.WriteString(connection,
		"GET /decrypted HTTP/1.1\r\nHost: demo.dir\r\nConnection: close\r\n\r\n"); err != nil {
		t.Fatalf("write TLS request: %v", err)
	}
	response, err := io.ReadAll(connection)
	if err != nil {
		t.Fatalf("read TLS response: %v", err)
	}
	if !strings.Contains(string(response), "decrypted-https-origin") {
		t.Fatalf("response = %q, want decrypted-https-origin", response)
	}
	mutex.Lock()
	defer mutex.Unlock()
	if len(paths) != 2 || paths[0] != "/" || paths[1] != "/decrypted" {
		t.Fatalf("endpoint paths = %v, want probe / then /decrypted", paths)
	}
	for _, host := range hosts {
		if host != "lease.example.test" {
			t.Errorf("endpoint Host = %q, want lease.example.test", host)
		}
	}
}

func TestTLSTerminationRejectsInvalidLeafCertificatesFailClosed(t *testing.T) {
	otherAuthority := newTestLocalAuthority(t)
	cases := []struct {
		name    string
		prepare func(t *testing.T, authority testLocalAuthority, dir string)
	}{
		{
			name: "missing leaf certificate",
			prepare: func(t *testing.T, authority testLocalAuthority, dir string) {
				authority.writeCA(t, dir)
			},
		},
		{
			name: "expired leaf certificate",
			prepare: func(t *testing.T, authority testLocalAuthority, dir string) {
				authority.writeCA(t, dir)
				authority.writeLeaf(t, dir, "herdr.dir", func(template *x509.Certificate) {
					template.NotBefore = time.Now().Add(-48 * time.Hour)
					template.NotAfter = time.Now().Add(-24 * time.Hour)
				})
			},
		},
		{
			name: "leaf certificate for another name",
			prepare: func(t *testing.T, authority testLocalAuthority, dir string) {
				authority.writeCA(t, dir)
				authority.writeLeaf(t, dir, "herdr.dir", func(template *x509.Certificate) {
					template.DNSNames = []string{"other.dir"}
				})
			},
		},
		{
			name: "leaf certificate signed by another CA",
			prepare: func(t *testing.T, authority testLocalAuthority, dir string) {
				authority.writeCA(t, dir)
				otherAuthority.writeLeaf(t, dir, "herdr.dir", nil)
			},
		},
		{
			name: "leaf key permissions too wide",
			prepare: func(t *testing.T, authority testLocalAuthority, dir string) {
				authority.writeCA(t, dir)
				keyPath := authority.writeLeaf(t, dir, "herdr.dir", nil)
				if err := os.Chmod(keyPath, 0o644); err != nil {
					t.Fatalf("chmod leaf key: %v", err)
				}
			},
		},
	}
	for _, tc := range cases {
					t.Run(tc.name, func(t *testing.T) {
			certDir := t.TempDir()
			authority := newTestLocalAuthority(t)
			tc.prepare(t, authority, certDir)
			var upstreamHits atomic.Int64
			upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
				upstreamHits.Add(1)
			}))
			t.Cleanup(upstream.Close)
			resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
				"herdr.dir": healthyLookup("herdr.dir", upstream.URL),
			}}
			_, proxyAddress := startServer(t, Config{
				Suffix:     ".dir",
				Services:   map[string]bool{"herdr": true},
				Resolver:   resolver,
				TLSCertDir: certDir,
			})
			connection, err := tls.DialWithDialer(
				&net.Dialer{Timeout: 2 * time.Second},
				"tcp",
				proxyAddress,
				&tls.Config{
					MinVersion:         tls.VersionTLS12,
					ServerName:         "herdr.dir",
					InsecureSkipVerify: true,
				},
			)
			if err == nil {
				connection.Close()
				t.Fatal("TLS handshake succeeded with an invalid local CA leaf")
			}
			if upstreamHits.Load() != 0 {
				t.Fatalf("upstream hits = %d, want 0", upstreamHits.Load())
			}
			if calls := resolver.callServices(); len(calls) != 0 {
				t.Fatalf("resolver calls = %v, want none on invalid certificate", calls)
			}
		})
	}
}

func TestTLSTerminationRejectsHTTPHostMismatchedWithSNI(t *testing.T) {
	authority := newTestLocalAuthority(t)
	certDir := t.TempDir()
	authority.writeCA(t, certDir)
	authority.writeLeaf(t, certDir, "herdr.dir", nil)
	var upstreamHits atomic.Int64
	upstream := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		upstreamHits.Add(1)
	}))
	t.Cleanup(upstream.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", upstream.URL),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:     ".dir",
		Services:   map[string]bool{"herdr": true},
		Resolver:   resolver,
		TLSCertDir: certDir,
	})
	connection := dialTerminatedTLS(t, proxyAddress, authority.roots(), "herdr.dir")
	defer connection.Close()
	if _, err := io.WriteString(connection,
		"GET / HTTP/1.1\r\nHost: other.dir\r\nConnection: close\r\n\r\n"); err != nil {
		t.Fatalf("write TLS request: %v", err)
	}
	response, err := io.ReadAll(connection)
	if err == nil && strings.Contains(string(response), "HTTP/") {
		t.Fatalf("mismatched Host response = %q, want connection closed without response", response)
	}
	if upstreamHits.Load() != 0 {
		t.Fatalf("upstream hits = %d, want 0", upstreamHits.Load())
	}
	if calls := resolver.callServices(); len(calls) != 0 {
		t.Fatalf("resolver calls = %v, want none for mismatched Host", calls)
	}
}

func TestNewServerValidatesTLSCertDirectoryFailClosed(t *testing.T) {
	validResolver := &fakeResolver{lookups: map[string]resolve.Lookup{}}
	filePath := filepath.Join(t.TempDir(), "not-a-directory")
	if err := os.WriteFile(filePath, []byte("file"), 0o600); err != nil {
		t.Fatalf("write file: %v", err)
	}
	emptyDir := t.TempDir()
	invalidCADir := t.TempDir()
	writeLocalCAFile(t, filepath.Join(invalidCADir, testCACertFileName), []byte("not a certificate"), 0o644)
	cases := []struct {
		name    string
		certDir string
	}{
		{"missing directory", filepath.Join(t.TempDir(), "missing")},
		{"regular file", filePath},
		{"missing CA certificate", emptyDir},
		{"invalid CA certificate", invalidCADir},
		{"blank directory", "   "},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			_, err := NewServer(Config{
				ListenAddr: "127.0.0.1:0",
				Services:   map[string]bool{"herdr": true},
				Resolver:   validResolver,
				TLSCertDir: tc.certDir,
			})
			if err == nil {
				t.Fatal("NewServer accepted an invalid TLS certificate directory")
			}
		})
	}
}
