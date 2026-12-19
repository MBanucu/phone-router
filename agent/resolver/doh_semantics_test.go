package resolver

import (
	"context"
	"net"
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

func TestResolverFallsBackToConfiguredUDPWhenDoHFails(t *testing.T) {
	var udpHits atomic.Int64
	upstream := startUDPUpstream(t, &udpHits)
	cfg := resolverConfig(t, "", "dir", upstream, "127.0.0.1")
	cfg.Resolver.UpstreamDoH = "https://doh.example.test/dns-query"
	_, address, _, _ := startTestServer(t, cfg, Options{
		LookupFunc: func(context.Context, string) (resolve.Lookup, error) {
			t.Fatal("directory lookup must not be used for a public name")
			return resolve.Lookup{}, nil
		},
		OnWarning: func(string) {},
	})
	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x7171, "public.example.com", dnsTypeA)))
	if response.rcode != rcodeNoError || len(response.answers) != 1 || response.answers[0].addr != "192.0.2.9" {
		t.Fatalf("fallback response = %+v, want UDP A 192.0.2.9", response)
	}
	if udpHits.Load() == 0 {
		t.Fatal("UDP upstream was not used as explicit fallback")
	}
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
		if _, err := server.forwardUDP(context.Background(), queryPacket(uint16(0x7200+index), "public.example.com", dnsTypeA)); err != nil {
			t.Fatalf("forward query %d: %v", index, err)
		}
	}
	if udpHits.Load() != 2 {
		t.Fatalf("UDP upstream hits = %d, want 2 (forwarded without resolver cache)", udpHits.Load())
	}
}
