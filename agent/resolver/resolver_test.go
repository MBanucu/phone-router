package resolver

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/dnswire"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const testToken = "resolver-secret-token"

const (
	dnsTypeA      = uint16(dnswire.TypeA)
	dnsTypeAAAA   = uint16(dnswire.TypeAAAA)
	rcodeNoError  = uint16(dnswire.RCodeNoError)
	rcodeFormErr  = uint16(dnswire.RCodeFormErr)
	rcodeServFail = uint16(dnswire.RCodeServFail)
	rcodeNXDomain = uint16(dnswire.RCodeNXDomain)
)

func TestResolverDefaultQueryBudgetFitsDNSClientTimeout(t *testing.T) {
	if DefaultQueryTimeout > 5*time.Second {
		t.Fatalf("DefaultQueryTimeout = %s, want at most 5s for DNS clients", DefaultQueryTimeout)
	}
}

func freeUDPAddress(t *testing.T) string {
	t.Helper()
	conn, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("reserve free UDP address: %v", err)
	}
	address := conn.LocalAddr().String()
	if err := conn.Close(); err != nil {
		t.Fatalf("close reserved UDP socket: %v", err)
	}
	return address
}

func resolverConfig(t *testing.T, listen, suffix, upstream, answer string) config.Config {
	t.Helper()
	if listen == "" {
		listen = freeUDPAddress(t)
	}
	return config.Config{
		DirectoryURL: "https://router.example.test",
		GadgetID:     "resolver-c",
		Token:        config.Token(testToken),
		Resolver: &config.ResolverConfig{
			Listen:   listen,
			Suffix:   suffix,
			Upstream: upstream,
			Answer:   answer,
		},
	}
}

func validLookup(now time.Time, service string, generation int64, expiresAt time.Time) resolve.Lookup {
	return resolve.Lookup{
		Service:    service,
		Provider:   "pinggy",
		Endpoint:   "https://tunnel.example.test",
		Generation: generation,
		IssuedAt:   now.UnixMilli(),
		ExpiresAt:  expiresAt.UnixMilli(),
		Health:     "healthy",
		Candidates: []resolve.Candidate{},
	}
}

func encodeTestName(name string) []byte {
	var out []byte
	if name != "" && name != "." {
		for _, label := range strings.Split(strings.TrimSuffix(name, "."), ".") {
			out = append(out, byte(len(label)))
			out = append(out, label...)
		}
	}
	return append(out, 0)
}

func queryPacket(id uint16, name string, qtype uint16) []byte {
	var out []byte
	header := make([]byte, 12)
	binary.BigEndian.PutUint16(header[0:2], id)
	binary.BigEndian.PutUint16(header[2:4], 0x0100)
	binary.BigEndian.PutUint16(header[4:6], 1)
	out = append(out, header...)
	out = append(out, encodeTestName(name)...)
	question := make([]byte, 4)
	binary.BigEndian.PutUint16(question[0:2], qtype)
	binary.BigEndian.PutUint16(question[2:4], 1)
	return append(out, question...)
}

type decodedAnswer struct {
	kind string
	addr string
	ttl  uint32
}

type decodedResponse struct {
	id         uint16
	flags      uint16
	rcode      uint16
	question   string
	questionTy uint16
	answers    []decodedAnswer
}

func decodeTestName(packet []byte, offset int) (string, int, error) {
	var labels []string
	next := -1
	pos := offset
	for jumps := 0; ; {
		if pos >= len(packet) {
			return "", 0, errors.New("truncated name")
		}
		length := int(packet[pos])
		if length == 0 {
			if next < 0 {
				next = pos + 1
			}
			return strings.Join(labels, "."), next, nil
		}
		if length&0xC0 == 0xC0 {
			if pos+1 >= len(packet) {
				return "", 0, errors.New("truncated pointer")
			}
			if next < 0 {
				next = pos + 2
			}
			pos = int(packet[pos]&0x3F)<<8 | int(packet[pos+1])
			jumps++
			if jumps > 20 {
				return "", 0, errors.New("pointer loop")
			}
			continue
		}
		if pos+1+length > len(packet) {
			return "", 0, errors.New("truncated label")
		}
		labels = append(labels, string(packet[pos+1:pos+1+length]))
		pos += 1 + length
	}
}

func decodeResponse(t *testing.T, packet []byte) decodedResponse {
	t.Helper()
	if len(packet) < 12 {
		t.Fatalf("response length = %d, want at least 12", len(packet))
	}
	result := decodedResponse{
		id:    binary.BigEndian.Uint16(packet[0:2]),
		flags: binary.BigEndian.Uint16(packet[2:4]),
		rcode: binary.BigEndian.Uint16(packet[2:4]) & 0x000F,
	}
	qdcount := int(binary.BigEndian.Uint16(packet[4:6]))
	ancount := int(binary.BigEndian.Uint16(packet[6:8]))
	offset := 12
	if qdcount == 1 {
		name, next, err := decodeTestName(packet, offset)
		if err != nil {
			t.Fatalf("decode question name: %v", err)
		}
		result.question = name
		if next+4 > len(packet) {
			t.Fatal("truncated question")
		}
		result.questionTy = binary.BigEndian.Uint16(packet[next : next+2])
		offset = next + 4
	}
	for index := 0; index < ancount; index++ {
		_, next, err := decodeTestName(packet, offset)
		if err != nil {
			t.Fatalf("decode answer %d name: %v", index, err)
		}
		if next+10 > len(packet) {
			t.Fatalf("truncated answer %d", index)
		}
		kind := binary.BigEndian.Uint16(packet[next : next+2])
		ttl := binary.BigEndian.Uint32(packet[next+4 : next+8])
		rdlength := int(binary.BigEndian.Uint16(packet[next+8 : next+10]))
		dataStart := next + 10
		if dataStart+rdlength > len(packet) {
			t.Fatalf("truncated answer %d data", index)
		}
		answer := decodedAnswer{ttl: ttl}
		switch kind {
		case dnsTypeA:
			answer.kind = "A"
			answer.addr = net.IP(packet[dataStart : dataStart+rdlength]).String()
		case dnsTypeAAAA:
			answer.kind = "AAAA"
			answer.addr = net.IP(packet[dataStart : dataStart+rdlength]).String()
		default:
			answer.kind = fmt.Sprintf("TYPE%d", kind)
		}
		result.answers = append(result.answers, answer)
		offset = dataStart + rdlength
	}
	return result
}

func exchangeUDP(t *testing.T, address string, packet []byte) []byte {
	t.Helper()
	conn, err := net.DialTimeout("udp", address, time.Second)
	if err != nil {
		t.Fatalf("dial resolver UDP: %v", err)
	}
	defer conn.Close()
	if err := conn.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
		t.Fatalf("set deadline: %v", err)
	}
	if _, err := conn.Write(packet); err != nil {
		t.Fatalf("write DNS query: %v", err)
	}
	buffer := make([]byte, 4096)
	n, err := conn.Read(buffer)
	if err != nil {
		t.Fatalf("read DNS response: %v", err)
	}
	return append([]byte(nil), buffer[:n]...)
}

func startTestServer(t *testing.T, cfg config.Config, opts Options) (*Server, string, context.CancelFunc, <-chan error) {
	t.Helper()
	listening := make(chan string, 1)
	opts.OnListening = func(address string) { listening <- address }
	if opts.ProbeFunc == nil {
		opts.ProbeFunc = acceptEndpointProbe
	}
	server, err := New(cfg, opts)
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- server.Run(ctx) }()
	select {
	case address := <-listening:
		t.Cleanup(func() {
			cancel()
			select {
			case err := <-done:
				if err != nil && !errors.Is(err, context.Canceled) {
					t.Errorf("Run after cancel: %v", err)
				}
			case <-time.After(2 * time.Second):
				t.Error("server did not stop after cancellation")
			}
		})
		return server, address, cancel, done
	case err := <-done:
		t.Fatalf("server exited before listening: %v", err)
		return nil, "", nil, nil
	case <-time.After(2 * time.Second):
		t.Fatal("server did not report listening address")
		return nil, "", nil, nil
	}
}

func acceptEndpointProbe(context.Context, string) error {
	return nil
}

func TestResolveProbesLeaseAndRepeatsFailedCandidate(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	current := &now
	var sourceCalls atomic.Int64
	var probeCalls atomic.Int64
	var probes []string
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.9")
	_, address, _, _ := startTestServer(t, cfg, Options{
		Now: func() time.Time { return *current },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			call := sourceCalls.Add(1)
			if call == 1 {
				lookup := validLookup(*current, service, 1, current.Add(2*time.Minute))
				lookup.Endpoint = "https://dead.example.test"
				return lookup, nil
			}
			lookup := validLookup(*current, service, 2, current.Add(2*time.Minute))
			lookup.Endpoint = "https://live.example.test"
			return lookup, nil
		},
		ProbeFunc: func(_ context.Context, endpoint string) error {
			probeCalls.Add(1)
			probes = append(probes, endpoint)
			if endpoint == "https://dead.example.test" {
				return errors.New("HTTP 503")
			}
			return nil
		},
	})

	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(1, "herdr.dir", dnsTypeA)))
	if response.rcode != rcodeNoError || len(response.answers) != 1 ||
		response.answers[0].addr != "127.0.0.9" {
		t.Fatalf("response = %+v, want A 127.0.0.9", response)
	}
	if sourceCalls.Load() != 2 || probeCalls.Load() != 2 {
		t.Fatalf("calls source=%d probe=%d, want 2 and 2", sourceCalls.Load(), probeCalls.Load())
	}
	if len(probes) != 2 || probes[0] != "https://dead.example.test" ||
		probes[1] != "https://live.example.test" {
		t.Fatalf("probes = %v, want failed then accepted endpoint", probes)
	}
	cached := decodeResponse(t, exchangeUDP(t, address, queryPacket(2, "herdr.dir", dnsTypeA)))
	if cached.rcode != rcodeNoError || len(cached.answers) != 1 {
		t.Fatalf("cached response = %+v, want A answer", cached)
	}
	if sourceCalls.Load() != 2 || probeCalls.Load() != 2 {
		t.Fatalf("cached calls source=%d probe=%d, want no extra lookup/probe",
			sourceCalls.Load(), probeCalls.Load())
	}
}

func TestResolveFailsClosedWhenAllLeaseProbesFail(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	current := &now
	var sourceCalls atomic.Int64
	var probeCalls atomic.Int64
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.9")
	server, address, _, _ := startTestServer(t, cfg, Options{
		Now: func() time.Time { return *current },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			sourceCalls.Add(1)
			lookup := validLookup(*current, service, 1, current.Add(2*time.Minute))
			lookup.Endpoint = "https://dead.example.test"
			return lookup, nil
		},
		ProbeFunc: func(_ context.Context, _ string) error {
			probeCalls.Add(1)
			return errors.New("HTTP 503")
		},
	})

	if _, err := server.Resolve(context.Background(), "herdr"); !errors.Is(err, resolve.ErrProbeFailed) {
		t.Fatalf("Resolve error = %v, want ErrProbeFailed", err)
	}
	if sourceCalls.Load() != resolve.DefaultLeaseAttempts ||
		probeCalls.Load() != resolve.DefaultLeaseAttempts {
		t.Fatalf("calls source=%d probe=%d, want %d each",
			sourceCalls.Load(), probeCalls.Load(), resolve.DefaultLeaseAttempts)
	}
	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(3, "herdr.dir", dnsTypeA)))
	if response.rcode != rcodeServFail || len(response.answers) != 0 {
		t.Fatalf("response = %+v, want SERVFAIL without answers", response)
	}
}

func TestResolveKeepsUnexpiredOldGenerationWhenReplacementProbeFails(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	current := &now
	var sourceCalls atomic.Int64
	var probeFail atomic.Bool
	var warnings []string
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.9")
	server, err := New(cfg, Options{
		Now: func() time.Time { return *current },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			call := sourceCalls.Add(1)
			if call == 1 {
				lookup := validLookup(*current, service, 1, current.Add(2*time.Minute))
				lookup.Endpoint = "https://old.example.test"
				return lookup, nil
			}
			lookup := validLookup(*current, service, 2, current.Add(10*time.Minute))
			lookup.Endpoint = "https://new.example.test"
			return lookup, nil
		},
		ProbeFunc: func(_ context.Context, endpoint string) error {
			if probeFail.Load() {
				return errors.New("HTTP 503")
			}
			if endpoint != "https://old.example.test" {
				t.Fatalf("unexpected initial probe endpoint %q", endpoint)
			}
			return nil
		},
		OnWarning: func(message string) {
			warnings = append(warnings, message)
		},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	first, err := server.Resolve(context.Background(), "herdr")
	if err != nil || first.Generation != 1 {
		t.Fatalf("first resolve = %+v, %v; want generation 1", first, err)
	}

	probeFail.Store(true)
	*current = current.Add(35 * time.Second) // past cache TTL, before old lease expiry
	second, err := server.Resolve(context.Background(), "herdr")
	if err != nil || second.Generation != 1 || second.Endpoint != "https://old.example.test" {
		t.Fatalf("fallback resolve = %+v, %v; want unexpired generation 1 preserved", second, err)
	}
	if sourceCalls.Load() != 1+resolve.DefaultLeaseAttempts {
		t.Fatalf("source calls = %d, want %d (initial + bounded failed refresh)",
			sourceCalls.Load(), 1+resolve.DefaultLeaseAttempts)
	}
	if len(warnings) == 0 {
		t.Fatal("no warning recorded when keeping old generation after failed probe")
	}

	*current = current.Add(2 * time.Minute) // past old lease expiry
	if _, err := server.Resolve(context.Background(), "herdr"); !errors.Is(err, resolve.ErrProbeFailed) {
		t.Fatalf("expired resolve error = %v, want ErrProbeFailed fail-closed", err)
	}
}

func TestNewRejectsNegativeLeaseProbeOptions(t *testing.T) {
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	cases := []Options{
		{ProbeFunc: acceptEndpointProbe, LeaseAttempts: -1},
		{ProbeFunc: acceptEndpointProbe, ProbeTimeout: -time.Second},
	}
	for _, opts := range cases {
		if _, err := New(cfg, opts); err == nil {
			t.Fatal("New accepted negative lease probe option")
		}
	}
}

func TestServerAnswersDirectoryNameWithConfiguredAddressAndCachesLookup(t *testing.T) {
	now := time.Now()
	var calls atomic.Int64
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.9")
	_, address, _, _ := startTestServer(t, cfg, Options{
		Now: func() time.Time { return now },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			calls.Add(1)
			if service != "herdr.dir" {
				t.Errorf("lookup service = %q, want herdr.dir", service)
			}
			return validLookup(now, service, 1, now.Add(2*time.Minute)), nil
		},
	})

	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x1234, "herdr.dir", dnsTypeA)))
	if response.id != 0x1234 {
		t.Errorf("response id = %#x, want 0x1234", response.id)
	}
	if response.rcode != rcodeNoError || len(response.answers) != 1 {
		t.Fatalf("response = %+v, want NOERROR with one A answer", response)
	}
	if response.answers[0].kind != "A" || response.answers[0].addr != "127.0.0.9" {
		t.Errorf("answer = %+v, want A 127.0.0.9", response.answers[0])
	}
	if response.answers[0].ttl == 0 || response.answers[0].ttl > 30 {
		t.Errorf("TTL = %d, want bounded positive TTL <= 30", response.answers[0].ttl)
	}
	if response.flags&0x8000 == 0 || response.flags&0x0080 == 0 || response.flags&0x0100 == 0 {
		t.Errorf("flags = %#x, want QR, RA and echoed RD set", response.flags)
	}

	// Same name in different case is served from the fresh lookup cache.
	again := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x1235, "HeRdR.DiR", dnsTypeA)))
	if again.rcode != rcodeNoError || len(again.answers) != 1 || again.answers[0].addr != "127.0.0.9" {
		t.Fatalf("cached response = %+v, want A 127.0.0.9", again)
	}
	if calls.Load() != 1 {
		t.Fatalf("lookup calls = %d, want 1 within cache TTL", calls.Load())
	}

	// AAAA for an IPv4 answer is NODATA, not an error.
	aaaa := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x1236, "herdr.dir", dnsTypeAAAA)))
	if aaaa.rcode != rcodeNoError || len(aaaa.answers) != 0 {
		t.Fatalf("AAAA response = %+v, want NOERROR NODATA", aaaa)
	}
	txt := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x1237, "herdr.dir", 16)))
	if txt.rcode != rcodeNoError || len(txt.answers) != 0 {
		t.Fatalf("TXT response = %+v, want NOERROR NODATA", txt)
	}
	if calls.Load() != 1 {
		t.Fatalf("lookup calls = %d, want 1 after NODATA queries", calls.Load())
	}
}

func TestServerServesIPv6AnswerForAAAAOnly(t *testing.T) {
	now := time.Now()
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "::1")
	_, address, _, _ := startTestServer(t, cfg, Options{
		Now: func() time.Time { return now },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			return validLookup(now, service, 1, now.Add(time.Minute)), nil
		},
	})

	aaaa := decodeResponse(t, exchangeUDP(t, address, queryPacket(1, "web.dir", dnsTypeAAAA)))
	if aaaa.rcode != rcodeNoError || len(aaaa.answers) != 1 || aaaa.answers[0].kind != "AAAA" || aaaa.answers[0].addr != "::1" {
		t.Fatalf("AAAA response = %+v, want AAAA ::1", aaaa)
	}
	a := decodeResponse(t, exchangeUDP(t, address, queryPacket(2, "web.dir", dnsTypeA)))
	if a.rcode != rcodeNoError || len(a.answers) != 0 {
		t.Fatalf("A response = %+v, want NOERROR NODATA", a)
	}
}

func TestServerReturnsNXDomainForUnknownOrInvalidDirectoryNames(t *testing.T) {
	now := time.Now()
	var calls atomic.Int64
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	_, address, _, _ := startTestServer(t, cfg, Options{
		Now: func() time.Time { return now },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			calls.Add(1)
			return resolve.Lookup{}, fmt.Errorf("%w: service", resolve.ErrNotFound)
		},
	})

	missing := decodeResponse(t, exchangeUDP(t, address, queryPacket(7, "ghost.dir", dnsTypeA)))
	if missing.rcode != rcodeNXDomain || len(missing.answers) != 0 {
		t.Fatalf("missing response = %+v, want NXDOMAIN", missing)
	}
	if calls.Load() != 1 {
		t.Fatalf("lookup calls = %d, want 1", calls.Load())
	}
	invalid := decodeResponse(t, exchangeUDP(t, address, queryPacket(8, "-bad.dir", dnsTypeA)))
	if invalid.rcode != rcodeNXDomain {
		t.Fatalf("invalid response = %+v, want NXDOMAIN", invalid)
	}
	if calls.Load() != 1 {
		t.Fatalf("lookup calls = %d, want invalid service rejected before lookup", calls.Load())
	}
}

func TestServerForwardsNonDirectoryNamesToUpstream(t *testing.T) {
	upstreamConn, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen fake upstream: %v", err)
	}
	t.Cleanup(func() { upstreamConn.Close() })
	go func() {
		buffer := make([]byte, 4096)
		for {
			n, addr, err := upstreamConn.ReadFrom(buffer)
			if err != nil {
				return
			}
			query := append([]byte(nil), buffer[:n]...)
			parsed, err := dnswire.ParseQuery(query)
			if err != nil {
				continue
			}
			response, err := dnswire.BuildResponse(parsed, dnswire.Response{
				Answers: []dnswire.Answer{{
					Type: dnswire.TypeA,
					TTL:  60,
					Data: net.IPv4(192, 0, 2, 1).To4(),
				}},
				RCode: dnswire.RCodeNoError,
			})
			if err != nil {
				continue
			}
			if _, err := upstreamConn.WriteTo(response, addr); err != nil {
				return
			}
		}
	}()

	var calls atomic.Int64
	cfg := resolverConfig(t, "", "dir", upstreamConn.LocalAddr().String(), "127.0.0.1")
	_, address, _, _ := startTestServer(t, cfg, Options{
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			calls.Add(1)
			return resolve.Lookup{}, errors.New("local lookup must not be used for forwarded names")
		},
	})

	for _, name := range []string{"example.com", "herdr.notdir"} {
		response := decodeResponse(t, exchangeUDP(t, address, queryPacket(9, name, dnsTypeA)))
		if response.rcode != rcodeNoError || len(response.answers) != 1 ||
			response.answers[0].addr != "192.0.2.1" {
			t.Fatalf("forwarded %s response = %+v, want upstream A 192.0.2.1", name, response)
		}
	}
	if calls.Load() != 0 {
		t.Fatalf("local lookup calls = %d, want 0 for forwarded names", calls.Load())
	}
}

func TestServerServesUnexpiredStaleCacheWhenDirectoryUnreachableAndFailsClosedAfterExpiry(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	current := &now
	var calls atomic.Int64
	var fail atomic.Bool
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	_, address, _, _ := startTestServer(t, cfg, Options{
		Now: func() time.Time { return *current },
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			calls.Add(1)
			if fail.Load() {
				return resolve.Lookup{}, fmt.Errorf("%w: timeout", resolve.ErrUnreachable)
			}
			return validLookup(*current, service, 1, current.Add(2*time.Minute)), nil
		},
	})

	first := decodeResponse(t, exchangeUDP(t, address, queryPacket(1, "herdr.dir", dnsTypeA)))
	if first.rcode != rcodeNoError || len(first.answers) != 1 {
		t.Fatalf("first response = %+v, want A answer", first)
	}
	fail.Store(true)
	*current = current.Add(35 * time.Second) // past 30 s cache TTL, still before lease expiry
	stale := decodeResponse(t, exchangeUDP(t, address, queryPacket(2, "herdr.dir", dnsTypeA)))
	if stale.rcode != rcodeNoError || len(stale.answers) != 1 || stale.answers[0].addr != "127.0.0.1" {
		t.Fatalf("stale response = %+v, want cached A answer before expiry", stale)
	}
	if calls.Load() != 2 {
		t.Fatalf("lookup calls = %d, want 2 after cache TTL expired", calls.Load())
	}
	*current = current.Add(2 * time.Minute) // past lease expiry
	expired := decodeResponse(t, exchangeUDP(t, address, queryPacket(3, "herdr.dir", dnsTypeA)))
	if expired.rcode != rcodeServFail || len(expired.answers) != 0 {
		t.Fatalf("expired response = %+v, want SERVFAIL", expired)
	}
}

func TestServerReturnsFormErrForMalformedQueryAndKeepsServing(t *testing.T) {
	now := time.Now()
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	_, address, _, _ := startTestServer(t, cfg, Options{
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			return validLookup(now, service, 1, now.Add(time.Minute)), nil
		},
	})

	malformed := make([]byte, 12)
	binary.BigEndian.PutUint16(malformed[0:2], 0x2222)
	binary.BigEndian.PutUint16(malformed[2:4], 0x0100)
	response := decodeResponse(t, exchangeUDP(t, address, malformed))
	if response.id != 0x2222 || response.rcode != rcodeFormErr {
		t.Fatalf("FORMERR response = %+v, want id 0x2222 rcode FORMERR", response)
	}

	valid := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x2223, "herdr.dir", dnsTypeA)))
	if valid.rcode != rcodeNoError || len(valid.answers) != 1 {
		t.Fatalf("valid response after malformed query = %+v, want A answer", valid)
	}
}

func TestServerRejectsOversizedNameWithFormErr(t *testing.T) {
	now := time.Now()
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	_, address, _, _ := startTestServer(t, cfg, Options{
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			return validLookup(now, service, 1, now.Add(time.Minute)), nil
		},
	})

	name := strings.Repeat("a", 63) + "." + strings.Repeat("b", 63) + "." +
		strings.Repeat("c", 63) + "." + strings.Repeat("d", 62)
	response := decodeResponse(t, exchangeUDP(t, address, queryPacket(0x3333, name, dnsTypeA)))
	if response.id != 0x3333 || response.rcode != rcodeFormErr {
		t.Fatalf("oversized name response = %+v, want id 0x3333 FORMERR", response)
	}
}

func TestResolveCacheIsGenerationMonotonicAndExpiresFailClosed(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	current := &now
	var calls atomic.Int64
	var mode atomic.Int64
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	lookup := func(_ context.Context, service string) (resolve.Lookup, error) {
		calls.Add(1)
		switch mode.Load() {
		case 0:
			return validLookup(*current, service, 1, current.Add(2*time.Minute)), nil
		case 1:
			return validLookup(*current, service, 2, current.Add(4*time.Minute)), nil
		case 2:
			// A stale lower generation answer must never downgrade the cache.
			return validLookup(*current, service, 1, current.Add(10*time.Minute)), nil
		case 3:
			return resolve.Lookup{}, fmt.Errorf("%w: timeout", resolve.ErrUnreachable)
		default:
			return resolve.Lookup{}, fmt.Errorf("%w: service", resolve.ErrNotFound)
		}
	}
	server, err := New(cfg, Options{
		Now:        func() time.Time { return *current },
		LookupFunc: lookup,
		ProbeFunc:  acceptEndpointProbe,
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}

	first, err := server.Resolve(context.Background(), "herdr")
	if err != nil || first.Generation != 1 {
		t.Fatalf("first resolve = %+v, %v; want generation 1", first, err)
	}
	again, err := server.Resolve(context.Background(), "herdr")
	if err != nil || again.Generation != 1 || calls.Load() != 1 {
		t.Fatalf("cached resolve = %+v, %v, calls=%d; want cached generation 1", again, err, calls.Load())
	}

	*current = current.Add(35 * time.Second)
	mode.Store(1)
	second, err := server.Resolve(context.Background(), "herdr")
	if err != nil || second.Generation != 2 {
		t.Fatalf("rotated resolve = %+v, %v; want generation 2", second, err)
	}

	*current = current.Add(35 * time.Second)
	mode.Store(2)
	staleAnswer, err := server.Resolve(context.Background(), "herdr")
	if err != nil || staleAnswer.Generation != 2 {
		t.Fatalf("stale lower generation resolve = %+v, %v; want generation 2 preserved", staleAnswer, err)
	}

	*current = current.Add(5 * time.Minute) // past generation 2 expiry
	mode.Store(3)
	if _, err := server.Resolve(context.Background(), "herdr"); !errors.Is(err, resolve.ErrUnreachable) {
		t.Fatalf("expired unreachable resolve error = %v, want ErrUnreachable", err)
	}

	mode.Store(4)
	if _, err := server.Resolve(context.Background(), "ghost"); !errors.Is(err, resolve.ErrNotFound) {
		t.Fatalf("not found resolve error = %v, want ErrNotFound", err)
	}
}

func TestResolveRemovesCachedServiceOnNotFound(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	current := &now
	var calls atomic.Int64
	var missing atomic.Bool
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	server, err := New(cfg, Options{
		Now:       func() time.Time { return *current },
		ProbeFunc: acceptEndpointProbe,
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			calls.Add(1)
			if missing.Load() {
				return resolve.Lookup{}, fmt.Errorf("%w: service", resolve.ErrNotFound)
			}
			return validLookup(*current, service, 3, current.Add(2*time.Minute)), nil
		},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	if _, err := server.Resolve(context.Background(), "herdr"); err != nil {
		t.Fatalf("initial Resolve: %v", err)
	}
	*current = current.Add(35 * time.Second)
	missing.Store(true)
	if _, err := server.Resolve(context.Background(), "herdr"); !errors.Is(err, resolve.ErrNotFound) {
		t.Fatalf("revoked resolve error = %v, want ErrNotFound", err)
	}
	missing.Store(false)
	if _, err := server.Resolve(context.Background(), "herdr"); err != nil {
		t.Fatalf("Resolve after re-registration: %v", err)
	}
	if calls.Load() != 3 {
		t.Fatalf("lookup calls = %d, want 3 (cache removed after 404)", calls.Load())
	}
}

func TestResolveCoalescesConcurrentLookupsForSameService(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	started := make(chan struct{})
	release := make(chan struct{})
	var calls atomic.Int64
	cfg := resolverConfig(t, "", "dir", "127.0.0.1:1", "127.0.0.1")
	server, err := New(cfg, Options{
		Now:       func() time.Time { return now },
		ProbeFunc: acceptEndpointProbe,
		LookupFunc: func(_ context.Context, service string) (resolve.Lookup, error) {
			if calls.Add(1) == 1 {
				close(started)
			}
			<-release
			return validLookup(now, service, 1, now.Add(time.Minute)), nil
		},
	})
	if err != nil {
		t.Fatalf("New: %v", err)
	}
	var wait sync.WaitGroup
	results := make(chan resolve.Lookup, 2)
	errs := make(chan error, 2)
	for index := 0; index < 2; index++ {
		wait.Add(1)
		go func() {
			defer wait.Done()
			lookup, err := server.Resolve(context.Background(), "herdr")
			results <- lookup
			errs <- err
		}()
	}
	<-started
	// Give the second caller time to join the in-flight lookup.
	time.Sleep(20 * time.Millisecond)
	close(release)
	wait.Wait()
	close(results)
	close(errs)
	for err := range errs {
		if err != nil {
			t.Fatalf("Resolve error: %v", err)
		}
	}
	for lookup := range results {
		if lookup.Generation != 1 {
			t.Fatalf("Resolve generation = %d, want 1", lookup.Generation)
		}
	}
	if calls.Load() != 1 {
		t.Fatalf("lookup calls = %d, want 1 coalesced lookup", calls.Load())
	}
}

func TestNewRejectsMissingResolverConfig(t *testing.T) {
	cfg := config.Config{
		DirectoryURL: "https://router.example.test",
		GadgetID:     "resolver-c",
		Token:        config.Token(testToken),
		Services:     []config.Service{{Name: "herdr", LocalPort: 7681, Provider: "pinggy"}},
	}
	if _, err := New(cfg, Options{}); err == nil {
		t.Fatal("New accepted config without a resolver block")
	}
}
