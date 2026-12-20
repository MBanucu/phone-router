package registrar_test

import (
	"context"
	"errors"
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/registrar"
)

func TestRegistrarClientDeclaresSSHServiceWithOneYearTTL(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})
	client, err := registrar.NewClient(fixture.apiAddr, testRegistrarHost, config.Token(testAPIKey))
	if err != nil {
		t.Fatalf("NewClient returned error: %v", err)
	}

	declaration, err := client.Register(context.Background(), "ssh.dir", "127.0.0.1:8022")
	if err != nil {
		t.Fatalf("Register returned error: %v", err)
	}
	if declaration.Name != "ssh.dir" || declaration.Origin != "127.0.0.1:8022" ||
		declaration.Generation != 1 || declaration.ExpiresAt <= 0 {
		t.Fatalf("declaration = %+v", declaration)
	}
	calls := fixture.declarer.snapshot()
	if len(calls) != 1 {
		t.Fatalf("declarer calls = %+v, want one", calls)
	}
	request := calls[0].request
	if request.Name != "ssh.dir" || request.Origin != "127.0.0.1:8022" {
		t.Fatalf("declaration request = %+v", request)
	}
	if request.Generation != 1 || request.TTLSeconds != 31536000 {
		t.Fatalf("declaration request = %+v, want generation 1 and one-year TTL", request)
	}

	deleted, deleteBody := fixture.request(t, "POST", "/api/delete", `{"name":"ssh.dir"}`)
	if deleted.StatusCode != 200 {
		t.Fatalf("delete status=%d body=%s", deleted.StatusCode, deleteBody)
	}
	fixture.declarer.setError(errors.New("foreign owner"))
	if _, err := client.Register(context.Background(), "ssh.dir", "127.0.0.1:8022"); err == nil ||
		!strings.Contains(err.Error(), "HTTP 502") {
		t.Fatalf("Register error = %v, want fail-closed HTTP 502", err)
	}
}

func TestRegistrarClientRejectsInvalidConfiguration(t *testing.T) {
	cases := []struct {
		apiListen string
		hostname  string
		apiKey    config.Token
	}{
		{"0.0.0.0:8088", testRegistrarHost, testAPIKey},
		{"127.0.0.1:8088", "bad host", testAPIKey},
		{"127.0.0.1:8088", testRegistrarHost, ""},
	}
	for _, tc := range cases {
		if _, err := registrar.NewClient(tc.apiListen, tc.hostname, tc.apiKey); err == nil {
			t.Fatalf("NewClient accepted invalid config %+v", tc)
		}
	}
}
