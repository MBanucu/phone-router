package sshproxy

import (
	"bytes"
	"context"
	"errors"
	"io"
	"net"
	"reflect"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/resolve"
)

func startEchoServer(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen echo server: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer connection.Close()
				io.Copy(connection, connection)
			}()
		}
	}()
	return listener.Addr().String()
}

func startBannerServer(t *testing.T, banner string) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen banner server: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer connection.Close()
				_, _ = connection.Write([]byte(banner))
			}()
		}
	}()
	return listener.Addr().String()
}

func startSilentServer(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen silent server: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer connection.Close()
				_, _ = io.Copy(io.Discard, connection)
			}()
		}
	}()
	return listener.Addr().String()
}

func startNonSSHServer(t *testing.T) (string, *atomic.Int64) {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen non-SSH server: %v", err)
	}
	t.Cleanup(func() { listener.Close() })
	var received atomic.Int64
	go func() {
		for {
			connection, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer connection.Close()
				_, _ = connection.Write([]byte("HTTP/1.1 200 OK\r\n\r\n"))
				buffer := make([]byte, 256)
				for {
					read, err := connection.Read(buffer)
					received.Add(int64(read))
					if err != nil {
						return
					}
				}
			}()
		}
	}()
	return listener.Addr().String(), &received
}

func deadTCPAddress(t *testing.T) string {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen for dead target: %v", err)
	}
	address := listener.Addr().String()
	if err := listener.Close(); err != nil {
		t.Fatalf("close dead target listener: %v", err)
	}
	return address
}

func liveCandidate(kind, address string) resolve.Candidate {
	return resolve.Candidate{
		Kind:      kind,
		Address:   address,
		TTL:       60000,
		ExpiresAt: time.Now().Add(time.Minute).UnixMilli(),
	}
}

func lookupFor(now time.Time, endpoint string, candidates ...resolve.Candidate) resolve.Lookup {
	if candidates == nil {
		candidates = []resolve.Candidate{}
	}
	return resolve.Lookup{
		Service:    "ssh.dir",
		Provider:   "pinggy",
		Endpoint:   endpoint,
		Generation: 7,
		IssuedAt:   now.UnixMilli(),
		ExpiresAt:  now.Add(10 * time.Minute).UnixMilli(),
		Health:     "healthy",
		Candidates: candidates,
	}
}

type scriptedLookup struct {
	lookups []resolve.Lookup
	err     error
	calls   atomic.Int64
}

func (s *scriptedLookup) LookupContext(context.Context, string) (resolve.Lookup, error) {
	call := s.calls.Add(1)
	if s.err != nil {
		return resolve.Lookup{}, s.err
	}
	if int(call) > len(s.lookups) {
		return resolve.Lookup{}, errors.New("unexpected lookup call")
	}
	return s.lookups[call-1], nil
}

func mustResolver(t *testing.T, source resolve.LeaseSource) *Resolver {
	t.Helper()
	resolver, err := NewResolver(source)
	if err != nil {
		t.Fatalf("NewResolver: %v", err)
	}
	return resolver
}

func countDials(resolver *Resolver) *atomic.Int64 {
	var count atomic.Int64
	base := resolver.dialContext
	resolver.dialContext = func(ctx context.Context, network, address string) (net.Conn, error) {
		count.Add(1)
		return base(ctx, network, address)
	}
	return &count
}

func TestDialPipesBytesThroughCandidate(t *testing.T) {
	address := startEchoServer(t)
	stdout := &bytes.Buffer{}

	connection, err := Dial(context.Background(), Target{Kind: "hotspot", Address: address}, time.Second)
	if err != nil {
		t.Fatalf("Dial: %v", err)
	}
	defer connection.Close()
	err = Pipe(context.Background(), connection, strings.NewReader("echo through proxy\n"), stdout)

	if err != nil {
		t.Fatalf("Pipe: %v", err)
	}
	if stdout.String() != "echo through proxy\n" {
		t.Fatalf("stdout = %q, want echoed input", stdout.String())
	}
}

func TestDialRejectsNonTCPTargetWithoutDialing(t *testing.T) {
	var accepted atomic.Bool
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("listen: %v", err)
	}
	defer listener.Close()
	go func() {
		connection, err := listener.Accept()
		if err == nil {
			accepted.Store(true)
			connection.Close()
		}
	}()

	_, err = Dial(
		context.Background(),
		Target{Kind: "tunnel", Address: "https://" + listener.Addr().String()},
		time.Second,
	)

	if err == nil {
		t.Fatal("Dial accepted a tunnel target, want error")
	}
	if accepted.Load() {
		t.Fatal("Dial connected to a non-TCP target")
	}
}

func TestTCPTargetsKeepsRankedTCPCandidatesAndAddsDeduplicatedEndpoint(t *testing.T) {
	now := time.Now()
	expires := now.Add(time.Minute).UnixMilli()
	lookup := lookupFor(now, "tcp://192.0.2.30:2222",
		resolve.Candidate{Kind: "tunnel", Address: "https://tunnel.example.test", TTL: 1, ExpiresAt: expires},
		resolve.Candidate{Kind: "hotspot", Address: "10.0.0.2:22", TTL: 1, ExpiresAt: expires},
		resolve.Candidate{Kind: "lan", Address: "http://192.168.1.20:22", TTL: 1, ExpiresAt: expires},
		resolve.Candidate{Kind: "usb", Address: "10.0.0.2:22", TTL: 1, ExpiresAt: expires},
		resolve.Candidate{Kind: "loopback", Address: "127.0.0.1:8022", TTL: 1, ExpiresAt: expires},
	)

	targets := TCPTargets(lookup)

	want := []Target{
		{Kind: "hotspot", Address: "10.0.0.2:22", ExpiresAt: expires},
		{Kind: "loopback", Address: "127.0.0.1:8022", ExpiresAt: expires},
		{Kind: "endpoint", Address: "192.0.2.30:2222", ExpiresAt: lookup.ExpiresAt},
	}
	if !reflect.DeepEqual(targets, want) {
		t.Fatalf("TCPTargets = %+v, want %+v", targets, want)
	}
}

func TestTCPTargetsDoesNotDuplicateAddressAlreadyInCandidates(t *testing.T) {
	now := time.Now()
	lookup := lookupFor(now, "tcp://10.0.0.2:22", liveCandidate("hotspot", "10.0.0.2:22"))

	targets := TCPTargets(lookup)

	if len(targets) != 1 || targets[0].Kind != "hotspot" {
		t.Fatalf("TCPTargets = %+v, want only ranked hotspot candidate", targets)
	}
}

func TestResolverChoosesTCPEndpointWhenCandidatesHaveNoTCPPath(t *testing.T) {
	now := time.Now()
	banner := startBannerServer(t, "SSH-2.0-Test\r\n")
	source := &scriptedLookup{lookups: []resolve.Lookup{lookupFor(now, "tcp://"+banner,
		resolve.Candidate{Kind: "tunnel", Address: "https://tunnel.example.test", TTL: 1, ExpiresAt: now.Add(time.Minute).UnixMilli()},
	)}}

	target, err := mustResolver(t, source).Resolve(context.Background(), "ssh.dir")

	if err != nil {
		t.Fatalf("Resolve: %v", err)
	}
	if target.Kind != "endpoint" || target.Address != banner {
		t.Fatalf("target = %+v, want endpoint %s", target, banner)
	}
}

func TestResolverFailsClosedOnExpiredLookupWithoutProbing(t *testing.T) {
	now := time.Now()
	lookup := lookupFor(now, "tcp://192.0.2.10:2222")
	lookup.ExpiresAt = now.Add(-time.Millisecond).UnixMilli()
	source := &scriptedLookup{lookups: []resolve.Lookup{lookup}}
	resolver := mustResolver(t, source)
	dials := countDials(resolver)

	_, err := resolver.Resolve(context.Background(), "ssh.dir")

	if !errors.Is(err, resolve.ErrNotFound) {
		t.Fatalf("Resolve error = %v, want not found for expired lookup", err)
	}
	if source.calls.Load() != 1 {
		t.Fatalf("lookup calls = %d, want 1", source.calls.Load())
	}
	if dials.Load() != 0 {
		t.Fatalf("dial attempts = %d, want 0 before expiry check", dials.Load())
	}
}

func TestResolverRejectsStaleGenerationOnRepeat(t *testing.T) {
	now := time.Now()
	dead := deadTCPAddress(t)
	banner := startBannerServer(t, "SSH-2.0-Test\r\n")
	stale := lookupFor(now, "tcp://"+banner)
	stale.Generation = 6
	source := &scriptedLookup{lookups: []resolve.Lookup{
		lookupFor(now, "tcp://"+dead),
		stale,
	}}
	resolver := mustResolver(t, source)
	dials := countDials(resolver)

	_, err := resolver.Resolve(context.Background(), "ssh.dir")

	if !errors.Is(err, ErrStaleGeneration) {
		t.Fatalf("Resolve error = %v, want stale generation", err)
	}
	if source.calls.Load() != 2 {
		t.Fatalf("lookup calls = %d, want 2", source.calls.Load())
	}
	if dials.Load() != 1 {
		t.Fatalf("dial attempts = %d, want only the first failed probe", dials.Load())
	}
}

func TestResolverRepeatsLookupAfterFailedProbeAndChoosesLiveTarget(t *testing.T) {
	now := time.Now()
	dead := deadTCPAddress(t)
	banner := startBannerServer(t, "SSH-2.0-Test\r\n")
	source := &scriptedLookup{lookups: []resolve.Lookup{
		lookupFor(now, "tcp://"+dead),
		lookupFor(now, "tcp://"+banner),
	}}

	target, err := mustResolver(t, source).Resolve(context.Background(), "ssh.dir")

	if err != nil {
		t.Fatalf("Resolve: %v", err)
	}
	if target.Address != banner {
		t.Fatalf("target = %+v, want %s", target, banner)
	}
	if source.calls.Load() != 2 {
		t.Fatalf("lookup calls = %d, want 2", source.calls.Load())
	}
}

func TestResolverStopsAfterBoundedLookupAttempts(t *testing.T) {
	now := time.Now()
	dead := deadTCPAddress(t)
	source := &scriptedLookup{lookups: []resolve.Lookup{
		lookupFor(now, "tcp://"+dead),
		lookupFor(now, "tcp://"+dead),
		lookupFor(now, "tcp://"+dead),
	}}

	_, err := mustResolver(t, source).Resolve(context.Background(), "ssh.dir")

	if !errors.Is(err, resolve.ErrUnreachable) {
		t.Fatalf("Resolve error = %v, want unreachable", err)
	}
	if source.calls.Load() != 3 {
		t.Fatalf("lookup calls = %d, want 3", source.calls.Load())
	}
}

func TestResolverDoesNotRepeatAuthFailure(t *testing.T) {
	source := &scriptedLookup{err: resolve.ErrAuth}
	resolver := mustResolver(t, source)
	dials := countDials(resolver)

	_, err := resolver.Resolve(context.Background(), "ssh.dir")

	if !errors.Is(err, resolve.ErrAuth) {
		t.Fatalf("Resolve error = %v, want auth failure", err)
	}
	if source.calls.Load() != 1 {
		t.Fatalf("lookup calls = %d, want 1", source.calls.Load())
	}
	if dials.Load() != 0 {
		t.Fatalf("dial attempts = %d, want 0", dials.Load())
	}
}

func TestResolverAcceptsSilentTCPServerWithoutBanner(t *testing.T) {
	now := time.Now()
	silent := startSilentServer(t)
	source := &scriptedLookup{lookups: []resolve.Lookup{lookupFor(now, "tcp://"+silent)}}

	target, err := mustResolver(t, source).Resolve(context.Background(), "ssh.dir")

	if err != nil {
		t.Fatalf("Resolve: %v", err)
	}
	if target.Address != silent {
		t.Fatalf("target = %+v, want silent server %s", target, silent)
	}
}

func TestResolverRejectsNonSSHBannerWithoutSendingClientBytes(t *testing.T) {
	now := time.Now()
	address, received := startNonSSHServer(t)
	source := &scriptedLookup{lookups: []resolve.Lookup{lookupFor(now, "tcp://"+address)}}
	resolver := mustResolver(t, source)
	resolver.attempts = 1

	_, err := resolver.Resolve(context.Background(), "ssh.dir")

	if !errors.Is(err, resolve.ErrUnreachable) {
		t.Fatalf("Resolve error = %v, want unreachable", err)
	}
	if received.Load() != 0 {
		t.Fatalf("server received %d client bytes, want 0 from probe", received.Load())
	}
}
