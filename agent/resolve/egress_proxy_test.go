package resolve

import (
	"context"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/egressproxy"
	"github.com/MBanucu/phone-router/agent/internal/fakeconnect"
)

func TestProbeEndpointUsesEgressConnectForHTTPAndTCP(t *testing.T) {
	origin := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Method != http.MethodHead {
			t.Errorf("probe method = %s, want HEAD", request.Method)
		}
		writer.WriteHeader(http.StatusNoContent)
	}))
	t.Cleanup(origin.Close)
	originAddress := origin.Listener.Addr().String()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen TCP endpoint: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			connection.Close()
		}
	}()
	tcpAddress := listener.Addr().String()
	proxy, err := fakeconnect.New(func(target string) (net.Conn, error) {
		if target == "tcp-lease.example.test:443" {
			return net.Dial("tcp", tcpAddress)
		}
		return net.Dial("tcp", originAddress)
	}, nil)
	if err != nil {
		t.Fatalf("start fake proxy: %v", err)
	}
	t.Cleanup(proxy.Close)
	dialer, err := egressproxy.NewDialer("http://proxyuser:proxysecret@"+proxy.Listener.Addr().String(), "", time.Second)
	if err != nil {
		t.Fatalf("egressproxy.NewDialer: %v", err)
	}
	prober := NewProberWithDialer(nil, dialer.DialContext)

	if err := prober.ProbeEndpoint(context.Background(), "http://http-lease.example.test"); err != nil {
		t.Fatalf("ProbeEndpoint HTTP through CONNECT: %v", err)
	}
	if err := prober.ProbeEndpoint(context.Background(), "tcp://tcp-lease.example.test:443"); err != nil {
		t.Fatalf("ProbeEndpoint TCP through CONNECT: %v", err)
	}
	requests := proxy.Requests()
	if len(requests) != 2 {
		t.Fatalf("proxy requests = %+v, want two CONNECT tunnels", requests)
	}
	if requests[0].Target != "http-lease.example.test:80" ||
		requests[1].Target != "tcp-lease.example.test:443" {
		t.Errorf("CONNECT targets = %q, %q", requests[0].Target, requests[1].Target)
	}
}

func TestProbeEndpointHonorsNoProxyForEgressProxy(t *testing.T) {
	origin := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		writer.WriteHeader(http.StatusNoContent)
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
	dialer, err := egressproxy.NewDialer("http://"+proxy.Listener.Addr().String(), "127.0.0.1", time.Second)
	if err != nil {
		t.Fatalf("egressproxy.NewDialer: %v", err)
	}
	prober := NewProberWithDialer(nil, dialer.DialContext)
	if err := prober.ProbeEndpoint(context.Background(), origin.URL); err != nil {
		t.Fatalf("ProbeEndpoint direct NO_PROXY: %v", err)
	}
	if requests := proxy.Requests(); len(requests) != 0 {
		t.Fatalf("proxy requests = %+v, want none for NO_PROXY target", requests)
	}
}
