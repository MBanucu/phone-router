package localproxy

import (
	"context"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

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
