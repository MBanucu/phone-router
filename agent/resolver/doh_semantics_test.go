package resolver

import (
	"context"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/MBanucu/phone-router/agent/dnswire"
	"github.com/MBanucu/phone-router/agent/resolve"
)

func startUDPUpstream(t *testing.T, hits *atomic.Int64) string {
	t.Helper()
	conn, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen UDP upstream: %v", err)
	}
	t.Cleanup(func() { conn.Close() })
	go func() {
		buffer := make([]byte, dnswire.MaxPacketSize)
		for {
			n, addr, err := conn.ReadFrom(buffer)
			if err != nil {
				return
			}
			hits.Add(1)
			query, err := dnswire.ParseQuery(buffer[:n])
			if err != nil {
				continue
			}
			response, err := dnswire.BuildResponse(query, dnswire.Response{
				Answers: []dnswire.Answer{{
					Type: dnswire.TypeA,
					TTL:  60,
					Data: net.ParseIP("192.0.2.9").To4(),
				}},
				RecursionAvailable: true,
			})
			if err == nil {
				_, _ = conn.WriteTo(response, addr)
			}
		}
	}()
	return conn.LocalAddr().String()
}

func TestResolverForwardsPublicQueriesWithoutUnboundedCache(t *testing.T) {
	var udpHits atomic.Int64
	upstream := startUDPUpstream(t, &udpHits)
	cfg := resolverConfig(t, "", "dir", upstream, "127.0.0.1")
	server, err := New(cfg, Options{
		LookupFunc: func(context.Context, string) (resolve.Lookup, error) {
			t.Fatal("directory lookup must not be used for a public name")
			return resolve.Lookup{}, nil
		},
		OnWarning: func(string) {},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	for index := 0; index < 2; index++ {
		if _, err := server.forwardUpstream(context.Background(), queryPacket(uint16(0x7200+index), "public.example.com", dnsTypeA)); err != nil {
			t.Fatalf("forward query %d: %v", index, err)
		}
	}
	if udpHits.Load() != 2 {
		t.Fatalf("UDP upstream hits = %d, want 2 (forwarded without resolver cache)", udpHits.Load())
	}
}

func TestResolverForwardsPublicQueryThroughLoopbackDoH(t *testing.T) {
	var contentTypes []string
	doh := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Method != http.MethodPost || request.URL.Path != "/dns-query" {
			http.Error(writer, "bad DoH request", http.StatusBadRequest)
			return
		}
		contentTypes = append(contentTypes, request.Header.Get("Content-Type"))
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
	}))
	t.Cleanup(doh.Close)
	cfg := resolverConfig(t, "", "dir", doh.URL+"/dns-query", "127.0.0.1")
	_, address, _, _ := startTestServer(t, cfg, Options{
		LookupFunc: func(context.Context, string) (resolve.Lookup, error) {
			t.Fatal("directory lookup must not be used for a public name")
			return resolve.Lookup{}, nil
		},
	})
	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x7272, "public.example.com", dnsTypeA)))
	if response.rcode != 0 || len(response.answers) != 1 || response.answers[0].addr != "192.0.2.7" {
		t.Fatalf("DoH response = %+v, want rcode 0 and A 192.0.2.7", response)
	}
	if len(contentTypes) != 1 || contentTypes[0] != "application/dns-message" {
		t.Fatalf("DoH content types = %v, want application/dns-message", contentTypes)
	}
}

func TestResolverDoHFailureReturnsServfailWithoutQueryNameInWarning(t *testing.T) {
	var warnings []string
	cfg := resolverConfig(t, "", "dir", "http://127.0.0.1:1/dns-query", "127.0.0.1")
	_, address, _, _ := startTestServer(t, cfg, Options{
		LookupFunc: func(context.Context, string) (resolve.Lookup, error) {
			t.Fatal("directory lookup must not be used for a public name")
			return resolve.Lookup{}, nil
		},
		OnWarning: func(message string) { warnings = append(warnings, message) },
	})
	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x7171, "secret-name.example.com", dnsTypeA)))
	if response.rcode != rcodeServFail {
		t.Fatalf("response rcode = %d, want SERVFAIL", response.rcode)
	}
	for _, warning := range warnings {
		if strings.Contains(warning, "secret-name") {
			t.Fatalf("warning leaked query name: %q", warning)
		}
	}
}
