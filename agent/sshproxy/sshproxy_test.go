package sshproxy

import (
	"bytes"
	"context"
	"io"
	"net"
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

func liveCandidate(kind, address string) resolve.Candidate {
	return resolve.Candidate{
		Kind:      kind,
		Address:   address,
		TTL:       60000,
		ExpiresAt: time.Now().Add(time.Minute).UnixMilli(),
	}
}

func TestDialPipesBytesThroughCandidate(t *testing.T) {
	address := startEchoServer(t)
	stdout := &bytes.Buffer{}

	connection, err := Dial(context.Background(), liveCandidate("hotspot", address), time.Second)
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

func TestDialRejectsNonTCPCandidateWithoutDialing(t *testing.T) {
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

	_, err = Dial(context.Background(), liveCandidate("tunnel", "https://"+listener.Addr().String()), time.Second)

	if err == nil {
		t.Fatal("Dial accepted a tunnel candidate, want error")
	}
	if accepted.Load() {
		t.Fatal("Dial connected to a non-TCP candidate")
	}
}
