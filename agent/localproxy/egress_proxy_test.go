package localproxy

import (
	"crypto/tls"
	"crypto/x509"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/internal/fakeconnect"
	"github.com/MBanucu/phone-router/agent/resolve"
)

func TestLocalProxyProbesAndForwardsThroughEgressConnectProxy(t *testing.T) {
	var originHits atomic.Int64
	origin := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		originHits.Add(1)
		if request.Method == http.MethodHead {
			writer.WriteHeader(http.StatusNoContent)
			return
		}
		if request.Host != "herdr.dir" {
			t.Errorf("origin Host = %q, want herdr.dir", request.Host)
		}
		io.WriteString(writer, "proxied-origin")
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
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", "http://lease.example.test"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:      ".dir",
		Services:    map[string]bool{"herdr": true},
		Resolver:    resolver,
		EgressProxy: "http://proxyuser:proxysecret@" + proxy.Listener.Addr().String(),
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/through-egress")
	if err != nil {
		t.Fatalf("request through local proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "proxied-origin" {
		t.Fatalf("body = %q, want proxied-origin", body)
	}
	if originHits.Load() != 2 {
		t.Fatalf("origin hits = %d, want HEAD probe plus forwarded GET", originHits.Load())
	}
	requests := proxy.Requests()
	if len(requests) != 2 {
		t.Fatalf("proxy CONNECT requests = %+v, want probe and forward tunnels", requests)
	}
	for _, request := range requests {
		if request.Target != "lease.example.test:80" {
			t.Errorf("CONNECT target = %q, want lease.example.test:80", request.Target)
		}
	}
}

func TestLocalProxyEgressProxyFailureFailsClosedBeforeOrigin(t *testing.T) {
	var originHits atomic.Int64
	origin := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		originHits.Add(1)
	}))
	t.Cleanup(origin.Close)
	proxy, err := fakeconnect.New(nil, func(fakeconnect.Request) string {
		return "HTTP/1.1 407 Proxy Authentication Required\r\n\r\n"
	})
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", "http://lease.example.test"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:      ".dir",
		Services:    map[string]bool{"herdr": true},
		Resolver:    resolver,
		EgressProxy: "http://baduser:badsecret@" + proxy.Listener.Addr().String(),
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/")
	if err == nil {
		response.Body.Close()
		t.Fatal("request succeeded despite failing egress proxy")
	}
	if originHits.Load() != 0 {
		t.Fatalf("origin hits = %d, want 0 on egress proxy failure", originHits.Load())
	}
}

func TestLocalProxyEgressProxyHonorsNoProxy(t *testing.T) {
	origin := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		io.WriteString(writer, "direct-origin")
	}))
	t.Cleanup(origin.Close)
	proxy, err := fakeconnect.New(func(string) (net.Conn, error) {
		t.Error("proxy was dialed for NO_PROXY target")
		return nil, nil
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"herdr.dir": healthyLookup("herdr.dir", origin.URL),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:      ".dir",
		Services:    map[string]bool{"herdr": true},
		Resolver:    resolver,
		EgressProxy: "http://" + proxy.Listener.Addr().String(),
		NoProxy:     "127.0.0.1",
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://herdr.dir/direct")
	if err != nil {
		t.Fatalf("request through local proxy: %v", err)
	}
	defer response.Body.Close()
	body, _ := io.ReadAll(response.Body)
	if string(body) != "direct-origin" {
		t.Fatalf("body = %q, want direct-origin", body)
	}
	if requests := proxy.Requests(); len(requests) != 0 {
		t.Fatalf("proxy requests = %+v, want none for NO_PROXY", requests)
	}
}

func TestNewServerRejectsInvalidEgressProxyFailClosed(t *testing.T) {
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{}}
	_, err := NewServer(Config{
		ListenAddr:  "127.0.0.1:0",
		Services:    map[string]bool{"herdr": true},
		Resolver:    resolver,
		EgressProxy: "socks5://user:secret@proxy.example.test:1080",
	})
	if err == nil {
		t.Fatal("NewServer accepted invalid egressProxy")
	}
	if strings.Contains(err.Error(), "secret") || strings.Contains(err.Error(), "user") {
		t.Fatalf("NewServer error leaked egress proxy credentials: %v", err)
	}
}

func TestLocalProxyHTTPSTunnelReceivesEndpointHostHeader(t *testing.T) {
	certificate, roots := testCertificate(t, []string{"lease.example.test"})
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen TLS endpoint: %v", err)
	}
	var mutex sync.Mutex
	var hosts []string
	server := &http.Server{Handler: http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		mutex.Lock()
		hosts = append(hosts, request.Host)
		mutex.Unlock()
		if request.Host != "lease.example.test" {
			if hijacker, ok := writer.(http.Hijacker); ok {
				if connection, _, err := hijacker.Hijack(); err == nil {
					connection.Close()
				}
			}
			return
		}
		if request.Method == http.MethodHead {
			writer.WriteHeader(http.StatusNoContent)
			return
		}
		io.WriteString(writer, "https-tunnel-origin")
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
		if target != "lease.example.test:443" {
			t.Errorf("CONNECT target = %q, want lease.example.test:443", target)
		}
		return net.Dial("tcp", listener.Addr().String())
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"demo.dir": healthyLookup("demo.dir", "https://lease.example.test"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:               ".dir",
		Services:             map[string]bool{"demo": true},
		Resolver:             resolver,
		EgressProxy:          "http://proxyuser:proxysecret@" + proxy.Listener.Addr().String(),
		RootCAs:              roots,
		EndpointHostServices: map[string]bool{"demo": true},
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://demo.dir/from-live")
	if err != nil {
		t.Fatalf("request through local proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "https-tunnel-origin" {
		t.Fatalf("body = %q, want https-tunnel-origin", body)
	}
	mutex.Lock()
	defer mutex.Unlock()
	if len(hosts) != 2 {
		t.Fatalf("endpoint hosts = %v, want HEAD probe and GET", hosts)
	}
	for _, host := range hosts {
		if host != "lease.example.test" {
			t.Errorf("endpoint Host = %q, want lease.example.test", host)
		}
	}
}

func TestLocalProxyPreservesVirtualHostByDefault(t *testing.T) {
	var gotHost string
	upstream := httptest.NewTLSServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Method == http.MethodHead {
			writer.WriteHeader(http.StatusNoContent)
			return
		}
		gotHost = request.Host
		if request.Host != "demo.dir" {
			http.Error(writer, "wrong virtual host", http.StatusBadRequest)
			return
		}
		io.WriteString(writer, "virtual-host-origin")
	}))
	t.Cleanup(upstream.Close)
	roots := x509.NewCertPool()
	roots.AddCert(upstream.Certificate())
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"demo.dir": healthyLookup("demo.dir", upstream.URL),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:   ".dir",
		Services: map[string]bool{"demo": true},
		Resolver: resolver,
		RootCAs:  roots,
	})
	response, err := proxyHTTPClient(proxyAddress).Get("http://demo.dir/vhost")
	if err != nil {
		t.Fatalf("request through local proxy: %v", err)
	}
	defer response.Body.Close()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "virtual-host-origin" || gotHost != "demo.dir" {
		t.Fatalf("body = %q, host = %q, want virtual-host-origin and demo.dir", body, gotHost)
	}
}

func TestLocalProxyHTTPSSupportsAbsoluteFormAndHTTP10(t *testing.T) {
	certificate, roots := testCertificate(t, []string{"lease.example.test"})
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen TLS endpoint: %v", err)
	}
	var mutex sync.Mutex
	var requests []string
	server := &http.Server{Handler: http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Method == http.MethodHead {
			writer.WriteHeader(http.StatusNoContent)
			return
		}
		mutex.Lock()
		requests = append(requests, request.Host+" "+request.RequestURI)
		mutex.Unlock()
		io.WriteString(writer, "edge-ok")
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
		if target != "lease.example.test:443" {
			t.Errorf("CONNECT target = %q, want lease.example.test:443", target)
		}
		return net.Dial("tcp", listener.Addr().String())
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"demo.dir": healthyLookup("demo.dir", "https://lease.example.test"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:               ".dir",
		Services:             map[string]bool{"demo": true},
		Resolver:             resolver,
		EgressProxy:          "http://" + proxy.Listener.Addr().String(),
		RootCAs:              roots,
		EndpointHostServices: map[string]bool{"demo": true},
	})
	for _, raw := range []string{
		"GET http://demo.dir/abs?q=1 HTTP/1.1\r\nHost: demo.dir\r\nConnection: close\r\n\r\n",
		"GET /ten HTTP/1.0\r\nHost: demo.dir\r\n\r\n",
	} {
		connection, err := net.DialTimeout("tcp", proxyAddress, time.Second)
		if err != nil {
			t.Fatalf("dial local proxy: %v", err)
		}
		if _, err := io.WriteString(connection, raw); err != nil {
			connection.Close()
			t.Fatalf("write request: %v", err)
		}
		if tcp, ok := connection.(*net.TCPConn); ok {
			_ = tcp.CloseWrite()
		}
		response, err := io.ReadAll(connection)
		connection.Close()
		if err != nil {
			t.Fatalf("read response for %q: %v", raw, err)
		}
		if !strings.Contains(string(response), "edge-ok") {
			t.Fatalf("response for %q = %q, want edge-ok", raw, response)
		}
	}
	mutex.Lock()
	if len(requests) != 2 {
		mutex.Unlock()
		t.Fatalf("upstream requests = %v, want two", requests)
	}
	if requests[0] != "lease.example.test /abs?q=1" || requests[1] != "lease.example.test /ten" {
		got := append([]string(nil), requests...)
		mutex.Unlock()
		t.Fatalf("upstream requests = %v, want endpoint Host and origin-form targets", got)
	}
	mutex.Unlock()

	connection, err := net.DialTimeout("tcp", proxyAddress, time.Second)
	if err != nil {
		t.Fatalf("dial local proxy no-host: %v", err)
	}
	io.WriteString(connection, "GET / HTTP/1.0\r\n\r\n")
	response, _ := io.ReadAll(connection)
	connection.Close()
	if strings.Contains(string(response), "edge-ok") {
		t.Fatal("HTTP/1.0 request without Host reached the origin")
	}
	mutex.Lock()
	defer mutex.Unlock()
	if len(requests) != 2 {
		t.Fatalf("upstream requests after no-Host request = %v, want still two", requests)
	}
}

func TestLocalProxyPerServiceEndpointHostMode(t *testing.T) {
	certificate, roots := testCertificate(t, []string{"lease.example.test"})
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen TLS endpoint: %v", err)
	}
	var mutex sync.Mutex
	var hosts []string
	server := &http.Server{Handler: http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		mutex.Lock()
		hosts = append(hosts, request.Host)
		mutex.Unlock()
		if request.Method == http.MethodHead {
			writer.WriteHeader(http.StatusNoContent)
			return
		}
		io.WriteString(writer, "host-ok")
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
	egressProxy, err := fakeconnect.New(func(target string) (net.Conn, error) {
		if target != "lease.example.test:443" {
			t.Errorf("CONNECT target = %q, want lease.example.test:443", target)
		}
		return net.Dial("tcp", listener.Addr().String())
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(egressProxy.Close)
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{
		"demo.dir":  healthyLookup("demo.dir", "https://lease.example.test"),
		"vhost.dir": healthyLookup("vhost.dir", "https://lease.example.test"),
	}}
	_, proxyAddress := startServer(t, Config{
		Suffix:               ".dir",
		Services:             map[string]bool{"demo": true, "vhost": true},
		Resolver:             resolver,
		RootCAs:              roots,
		EgressProxy:          "http://" + egressProxy.Listener.Addr().String(),
		EndpointHostServices: map[string]bool{"demo": true},
	})
	client := proxyHTTPClient(proxyAddress)
	for _, service := range []string{"demo", "vhost"} {
		response, err := client.Get("http://" + service + ".dir/")
		if err != nil {
			t.Fatalf("request %s through local proxy: %v", service, err)
		}
		io.Copy(io.Discard, response.Body)
		response.Body.Close()
	}
	mutex.Lock()
	defer mutex.Unlock()
	want := map[string]string{"demo.dir": "lease.example.test", "vhost.dir": "vhost.dir"}
	if len(hosts) != 4 {
		t.Fatalf("endpoint hosts = %v, want HEAD+GET per service", hosts)
	}
	foundDemo, foundVhost := false, false
	for _, host := range hosts {
		if host == want["demo.dir"] {
			foundDemo = true
		}
		if host == want["vhost.dir"] {
			foundVhost = true
		}
	}
	if !foundDemo || !foundVhost {
		t.Fatalf("endpoint hosts = %v, want demo rewritten and vhost preserved", hosts)
	}
}

func TestPerServiceEndpointHostModeNormalizesDirectoryNameIdentity(t *testing.T) {
	resolver := &fakeResolver{lookups: map[string]resolve.Lookup{}}
	cases := []Config{
		{
			Suffix:               ".dir",
			Services:             map[string]bool{"demo.dir": true},
			EndpointHostServices: map[string]bool{"demo.dir": true},
		},
		{
			Suffix:               ".dir",
			Services:             map[string]bool{"demo": true},
			EndpointHostServices: map[string]bool{"demo.dir": true},
		},
	}
	for index, cfg := range cases {
		cfg.ListenAddr = "127.0.0.1:0"
		cfg.Resolver = resolver
		server, err := NewServer(cfg)
		if err != nil {
			t.Fatalf("case %d NewServer: %v", index, err)
		}
		if !server.services["demo"] || !server.endpointHostServices["demo"] {
			t.Fatalf("case %d services=%v endpointHost=%v, want normalized demo", index, server.services, server.endpointHostServices)
		}
	}
}
