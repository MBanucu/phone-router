package tunnel_test

import (
	"reflect"
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/tunnel"
)

func TestCommandMirrorsJavaProviderTemplatesWithoutShell(t *testing.T) {
	knownHosts := "/tmp/phone-router/known_hosts"
	sshOptions := []string{
		"-o", "ExitOnForwardFailure=yes",
		"-o", "StrictHostKeyChecking=accept-new",
		"-o", "UserKnownHostsFile=" + knownHosts,
		"-o", "GlobalKnownHostsFile=/dev/null",
		"-o", "ServerAliveInterval=30",
	}
	cases := []struct {
		provider string
		want     []string
	}{
		{
			"cloudflare-quick",
			[]string{"cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:7681"},
		},
		{
			"pinggy",
			append(append([]string{"ssh"}, sshOptions...),
				"-p", "443", "-T", "-o", "BatchMode=yes", "-R0:localhost:7681", "free.pinggy.io"),
		},
		{
			"localhost-run",
			append(append([]string{"ssh"}, sshOptions...),
				"-T", "-o", "BatchMode=yes", "-R80:localhost:7681", "nokey@localhost.run"),
		},
		{
			"serveo",
			append(append([]string{"ssh"}, sshOptions...),
				"-p", "443", "-T", "-R80:localhost:7681", "serveo.net"),
		},
		{
			"tailscale-serve",
			[]string{"tailscale", "serve", "--http=7681", "http://127.0.0.1:7681"},
		},
		{
			"zrok",
			[]string{"zrok2", "share", "public", "--headless", "http://127.0.0.1:7681"},
		},
	}
	for _, tc := range cases {
		t.Run(tc.provider, func(t *testing.T) {
			command, err := tunnel.Command(tc.provider, 7681, knownHosts)
			if err != nil {
				t.Fatalf("Command returned error: %v", err)
			}
			if !reflect.DeepEqual(command, tc.want) {
				t.Fatalf("command = %#v, want %#v", command, tc.want)
			}
			for _, part := range command {
				if strings.ContainsAny(part, ";&|`$") {
					t.Errorf("command part %q contains shell metacharacters", part)
				}
			}
		})
	}
}

func TestCommandForProtocolUsesPinggyTCPDestination(t *testing.T) {
	knownHosts := "/tmp/phone-router/known_hosts"
	command, err := tunnel.CommandForProtocol("pinggy", "tcp", 8022, knownHosts)
	if err != nil {
		t.Fatalf("CommandForProtocol returned error: %v", err)
	}
	if got := command[len(command)-1]; got != "tcp@free.pinggy.io" {
		t.Fatalf("pinggy tcp destination = %q, want tcp@free.pinggy.io", got)
	}
	if !contains(command, "-R0:localhost:8022") {
		t.Fatalf("command = %#v, want forward to localhost:8022", command)
	}
	for _, test := range []struct {
		provider string
		protocol string
	}{
		{"cloudflare-quick", "tcp"},
		{"pinggy", "udp"},
		{"pinggy", "made-up"},
	} {
		if _, err := tunnel.CommandForProtocol(test.provider, test.protocol, 8022, knownHosts); err == nil {
			t.Errorf("CommandForProtocol(%q, %q) unexpectedly succeeded", test.provider, test.protocol)
		}
	}
}

func contains(values []string, want string) bool {
	for _, value := range values {
		if value == want {
			return true
		}
	}
	return false
}

func TestCommandRejectsUnsupportedProviderAndBadPort(t *testing.T) {
	for _, provider := range []string{"auto", "bore", "tailscale-funnel", "ngrok-direct", "made-up"} {
		if _, err := tunnel.Command(provider, 8080, "/tmp/known_hosts"); err == nil {
			t.Errorf("Command unexpectedly accepted provider %q", provider)
		}
	}
	for _, port := range []int{0, -1, 65536} {
		if _, err := tunnel.Command("cloudflare-quick", port, ""); err == nil {
			t.Errorf("Command unexpectedly accepted local port %d", port)
		}
	}
}

func TestParseEndpointMatchesJavaProviderRules(t *testing.T) {
	cases := []struct {
		provider string
		line     string
		want     string
	}{
		{"cloudflare-quick", "INF |  https://alpha-one.trycloudflare.com  |", "https://alpha-one.trycloudflare.com"},
		{"cloudflare-quick", "url=https://alpha.trycloudflare.com.evil", ""},
		{"cloudflare-quick", "url=https://www.trycloudflare.com", ""},
		{"pinggy", "Forwarding HTTP at https://abc.pinggy.link", "https://abc.pinggy.link"},
		{"pinggy", "tcp://abc.pinggy.link:1234", "tcp://abc.pinggy.link:1234"},
		{"pinggy", "https://free.pinggy.io:443", ""},
		{"pinggy", "tcp://abc.pinggy.link:99999", ""},
		{"localhost-run", "tunnel at https://abc.lhr.life", "https://abc.lhr.life"},
		{"localhost-run", "https://admin.localhost.run", ""},
		{"serveo", "Visit https://abc.serveo.net", "https://abc.serveo.net"},
		{"serveo", "https://www.serveo.net", ""},
		{"tailscale-serve", "Available at https://node.tail1234.ts.net", "https://node.tail1234.ts.net"},
		{"tailscale-serve", "https://node.tail1234.ts.net:8443", "https://node.tail1234.ts.net:8443"},
		{"tailscale-serve", "https://ts.net", ""},
		{"tailscale-serve", "https://node.tail1234.ts.net:70000", ""},
		{"zrok", "share https://token123.share.zrok.io", "https://token123.share.zrok.io"},
		{"zrok", "https://token123.share.zrok.io.evil", ""},
		{"zrok", "https://token123.share.zrok.io:443", ""},
		{"cloudflare-quick", "no endpoint here", ""},
	}
	for _, tc := range cases {
		got, ok := tunnel.ParseEndpoint(tc.provider, tc.line)
		if tc.want == "" {
			if ok || got != "" {
				t.Errorf("ParseEndpoint(%q, %q) = %q/%v, want no endpoint", tc.provider, tc.line, got, ok)
			}
			continue
		}
		if !ok || got != tc.want {
			t.Errorf("ParseEndpoint(%q, %q) = %q/%v, want %q", tc.provider, tc.line, got, ok, tc.want)
		}
	}
	if _, ok := tunnel.ParseEndpoint("unsupported", "https://x.trycloudflare.com"); ok {
		t.Error("ParseEndpoint accepted an unsupported provider")
	}
}
