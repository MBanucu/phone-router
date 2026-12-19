package resolver

import (
	"context"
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
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/dnswire"
	"github.com/MBanucu/phone-router/agent/internal/fakeconnect"
	"github.com/MBanucu/phone-router/agent/resolve"
)

func TestResolverProbesLeaseThroughConfiguredEgressProxy(t *testing.T) {
	now := time.Now()
	origin := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Method != http.MethodHead {
			t.Errorf("probe method = %s, want HEAD", request.Method)
		}
		writer.WriteHeader(http.StatusNoContent)
	}))
	t.Cleanup(origin.Close)
	originAddress := origin.Listener.Addr().String()
	proxy, err := fakeconnect.New(func(target string) (net.Conn, error) {
		if target != "lease.example.test:80" {
			t.Errorf("CONNECT target = %q, want lease.example.test:80", target)
		}
		return net.Dial("tcp", originAddress)
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.9")
	cfg.EgressProxy = "http://proxyuser:proxysecret@" + proxy.Listener.Addr().String()
	server, err := New(cfg, Options{
		Now: func() time.Time { return now },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			lookup := validLookup(now, service, 1, now.Add(2*time.Minute))
			lookup.Endpoint = "http://lease.example.test"
			return lookup, nil
		},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	lookup, err := server.Resolve(context.Background(), "herdr.dir")
	if err != nil {
		t.Fatalf("Resolve: %v", err)
	}
	if lookup.Generation != 1 {
		t.Fatalf("lookup = %+v, want generation 1", lookup)
	}
	requests := proxy.Requests()
	if len(requests) != 1 || requests[0].Target != "lease.example.test:80" {
		t.Fatalf("proxy requests = %+v, want one CONNECT to lease.example.test:80", requests)
	}
}

func TestResolverEgressProxyFailureReturnsServfail(t *testing.T) {
	now := time.Now()
	var proxyHits atomic.Int64
	proxy, err := fakeconnect.New(nil, func(fakeconnect.Request) string {
		proxyHits.Add(1)
		return "HTTP/1.1 502 Bad Gateway\r\n\r\n"
	})
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	cfg := config.Config{
		DirectoryURL: "https://router.example.test",
		GadgetID:     "resolver-c",
		Token:        config.Token(testToken),
		EgressProxy:  "http://" + proxy.Listener.Addr().String(),
		Resolver: &config.ResolverConfig{
			Listen:   freeUDPAddress(t),
			Suffix:   "dir",
			Upstream: "127.0.0.1:1",
			Answer:   "127.0.0.1",
		},
	}
	listening := make(chan string, 1)
	server, err := New(cfg, Options{
		Now: func() time.Time { return now },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			lookup := validLookup(now, service, 1, now.Add(2*time.Minute))
			lookup.Endpoint = "http://lease.example.test"
			return lookup, nil
		},
		OnListening: func(address string) { listening <- address },
		OnWarning:   func(string) {},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- server.Run(ctx) }()
	select {
	case <-listening:
	case <-time.After(2 * time.Second):
		t.Fatal("resolver did not listen")
	}
	t.Cleanup(func() {
		cancel()
		<-done
	})
	address := cfg.Resolver.Listen
	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x5151, "herdr.dir", dnsTypeA)))
	if response.rcode != rcodeServFail {
		t.Fatalf("response rcode = %d, want SERVFAIL", response.rcode)
	}
	if proxyHits.Load() != resolve.DefaultLeaseAttempts {
		t.Fatalf("proxy hits = %d, want %d bounded probe attempts", proxyHits.Load(), resolve.DefaultLeaseAttempts)
	}
	if len(proxy.Requests()) == 0 {
		t.Fatal("resolver did not dial the configured egress proxy")
	}
}

func testDoHCertificate(t *testing.T, names []string) (tls.Certificate, *x509.CertPool) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatalf("generate key: %v", err)
	}
	serial, err := rand.Int(rand.Reader, big.NewInt(1<<62))
	if err != nil {
		t.Fatalf("serial: %v", err)
	}
	template := &x509.Certificate{
		SerialNumber: serial,
		Subject:      pkix.Name{CommonName: names[0]},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().Add(time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		DNSNames:     names,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		t.Fatalf("create certificate: %v", err)
	}
	keyDER, err := x509.MarshalECPrivateKey(key)
	if err != nil {
		t.Fatalf("marshal key: %v", err)
	}
	certificate, err := tls.X509KeyPair(
		pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}),
		pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: keyDER}),
	)
	if err != nil {
		t.Fatalf("load key pair: %v", err)
	}
	parsed, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatalf("parse certificate: %v", err)
	}
	roots := x509.NewCertPool()
	roots.AddCert(parsed)
	return certificate, roots
}

func TestResolverForwardsPublicNameThroughEgressProxyDoH(t *testing.T) {
	certificate, roots := testDoHCertificate(t, []string{"doh.example.test"})
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen DoH origin: %v", err)
	}
	var mutex sync.Mutex
	var contentTypes []string
	server := &http.Server{Handler: http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Method != http.MethodPost || request.URL.Path != "/dns-query" {
			http.Error(writer, "bad DoH request", http.StatusBadRequest)
			return
		}
		body, err := io.ReadAll(request.Body)
		if err != nil {
			http.Error(writer, "read body", http.StatusBadRequest)
			return
		}
		query, err := dnswire.ParseQuery(body)
		if err != nil {
			http.Error(writer, "bad query", http.StatusBadRequest)
			return
		}
		mutex.Lock()
		contentTypes = append(contentTypes, request.Header.Get("Content-Type"))
		mutex.Unlock()
		response, err := dnswire.BuildResponse(query, dnswire.Response{
			Answers: []dnswire.Answer{{
				Type: dnswire.TypeA,
				TTL:  60,
				Data: net.ParseIP("192.0.2.7").To4(),
			}},
			RecursionAvailable: true,
		})
		if err != nil {
			http.Error(writer, "build response", http.StatusInternalServerError)
			return
		}
		writer.Header().Set("Content-Type", "application/dns-message")
		writer.Write(response)
	})}
	tlsListener := tls.NewListener(listener, &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{certificate},
	})
	go server.Serve(tlsListener)
	t.Cleanup(func() {
		server.Close()
		listener.Close()
	})
	proxy, err := fakeconnect.New(func(target string) (net.Conn, error) {
		if target != "doh.example.test:443" {
			t.Errorf("CONNECT target = %q, want doh.example.test:443", target)
		}
		return net.Dial("tcp", listener.Addr().String())
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	cfg.Resolver.Upstream = ""
	cfg.Resolver.UpstreamDoH = "https://doh.example.test/dns-query"
	cfg.EgressProxy = "http://proxyuser:proxysecret@" + proxy.Listener.Addr().String()
	_, address, _, _ := startTestServer(t, cfg, Options{
		LookupFunc: func(context.Context, string) (resolve.Lookup, error) {
			t.Fatal("directory lookup must not be used for a public name")
			return resolve.Lookup{}, nil
		},
		DoHRootCAs: roots,
	})
	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x6262, "public.example.com", dnsTypeA)))
	if response.rcode != 0 || len(response.answers) != 1 || response.answers[0].addr != "192.0.2.7" {
		t.Fatalf("DoH response = %+v, want rcode 0 and A 192.0.2.7", response)
	}
	requests := proxy.Requests()
	if len(requests) != 1 || requests[0].Target != "doh.example.test:443" {
		t.Fatalf("proxy requests = %+v, want one CONNECT to doh.example.test:443", requests)
	}
	mutex.Lock()
	defer mutex.Unlock()
	if len(contentTypes) != 1 || contentTypes[0] != "application/dns-message" {
		t.Fatalf("DoH content types = %v, want application/dns-message", contentTypes)
	}
}
