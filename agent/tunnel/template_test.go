package tunnel_test

import (
	"reflect"
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/tunnel"
)

func TestTemplateValidatesAllowlistedProviderAndRendersParameters(t *testing.T) {
	template := tunnel.Template{
		Provider: "cloudflare-quick",
		Protocol: "http",
		Argv: []string{
			"cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:{port}",
		},
	}
	if err := template.Validate(); err != nil {
		t.Fatalf("Validate rejected allowlisted template: %v", err)
	}
	command, err := template.Command(7684, "/tmp/known_hosts")
	if err != nil {
		t.Fatalf("Command returned error: %v", err)
	}
	want := []string{
		"cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:7684",
	}
	if !reflect.DeepEqual(command, want) {
		t.Fatalf("Command = %#v, want %#v", command, want)
	}

	lifetime := int64(3600)
	pinggy := tunnel.Template{
		Provider:        "pinggy",
		Protocol:        "http",
		LifetimeSeconds: &lifetime,
		Argv: []string{
			"ssh",
			"-o", "ExitOnForwardFailure=yes",
			"-o", "StrictHostKeyChecking=accept-new",
			"-o", "UserKnownHostsFile={knownHosts}",
			"-o", "GlobalKnownHostsFile=/dev/null",
			"-o", "ServerAliveInterval=30",
			"-p", "443", "-T", "-o", "BatchMode=yes",
			"-R0:localhost:{port}", "free.pinggy.io",
		},
	}
	rendered, err := pinggy.Command(8022, "/data/known_hosts")
	if err != nil {
		t.Fatalf("pinggy Command returned error: %v", err)
	}
	joined := strings.Join(rendered, " ")
	if !strings.Contains(joined, "UserKnownHostsFile=/data/known_hosts") ||
		!strings.Contains(joined, "localhost:8022") {
		t.Fatalf("pinggy rendered command = %#v", rendered)
	}
}

func TestTemplateRejectsArbitraryArgvLifetimeAndMalformedInput(t *testing.T) {
	lifetime := int64(3600)
	bad := []tunnel.Template{
		{Provider: "cloudflare-quick", Protocol: "http", Argv: []string{"sh", "-c", "id"}},
		{Provider: "cloudflare-quick", Protocol: "http", Argv: []string{
			"cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:{port}", "--extra",
		}},
		{Provider: "cloudflare-quick", Protocol: "http", Argv: []string{"cloudflared\n", "tunnel"}},
		{Provider: "pinggy", Protocol: "http", Argv: []string{"ssh"}},
		{Provider: "pinggy", Protocol: "http", LifetimeSeconds: &lifetime, Argv: []string{"ssh"}},
		{Provider: "made-up", Protocol: "http", Argv: []string{"cloudflared"}},
		{Provider: "cloudflare-quick", Protocol: "tcp", Argv: []string{"cloudflared"}},
	}
	for index, template := range bad {
		if err := template.Validate(); err == nil {
			t.Errorf("case %d: Validate accepted invalid template %#v", index, template)
		}
	}
	valid := tunnel.Template{
		Provider: "cloudflare-quick",
		Protocol: "http",
		Argv: []string{
			"cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:{port}",
		},
	}
	for _, port := range []int{0, -1, 65536} {
		if _, err := valid.Command(port, "/tmp/known"); err == nil {
			t.Errorf("Command accepted local port %d", port)
		}
	}
	pinggy := tunnel.Template{
		Provider:        "pinggy",
		Protocol:        "http",
		LifetimeSeconds: &lifetime,
		Argv: []string{
			"ssh",
			"-o", "ExitOnForwardFailure=yes",
			"-o", "StrictHostKeyChecking=accept-new",
			"-o", "UserKnownHostsFile={knownHosts}",
			"-o", "GlobalKnownHostsFile=/dev/null",
			"-o", "ServerAliveInterval=30",
			"-p", "443", "-T", "-o", "BatchMode=yes",
			"-R0:localhost:{port}", "free.pinggy.io",
		},
	}
	if _, err := pinggy.Command(7681, " "); err == nil {
		t.Fatal("Command accepted blank known_hosts path")
	}
	if _, err := pinggy.Command(7681, "/tmp/known\nbad"); err == nil {
		t.Fatal("Command accepted control character in known_hosts path")
	}
}
