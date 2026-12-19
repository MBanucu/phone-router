package main

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/internal/fakeconnect"
	"github.com/MBanucu/phone-router/agent/resolve"
)

func egressProxyEnv(proxyURL string) func(string) string {
	return func(name string) string {
		switch name {
		case config.TokenEnv:
			return cliToken
		case config.EgressProxyEnv:
			return proxyURL
		}
		return ""
	}
}

func TestRunPrintConfigRedactsEgressProxyCredentials(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxy": "http://file-user:file-secret@file-proxy.example.test:3128",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	var stdout, stderr bytes.Buffer
	code := run(
		[]string{"--config", configPath, "--print-config"},
		egressProxyEnv("http://env-user:env-secret@env-proxy.example.test:8080"),
		&stdout,
		&stderr)
	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	output := stdout.String()
	for _, secret := range []string{"env-user", "env-secret", "file-user", "file-secret", cliToken} {
		if strings.Contains(output, secret) {
			t.Fatalf("printed config leaked %q:\n%s", secret, output)
		}
	}
	if !strings.Contains(output, `"egressProxy"`) ||
		!strings.Contains(output, "env-proxy.example.test:8080") {
		t.Errorf("printed config missing redacted egressProxy:\n%s", output)
	}
}

func TestRunLocalProxyForwardsThroughEgressConnectProxy(t *testing.T) {
	origin := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		if request.Method == http.MethodHead {
			writer.WriteHeader(http.StatusNoContent)
			return
		}
		fmt.Fprint(writer, "cli-egress-origin")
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
	now := time.Now()
	directory := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		fmt.Fprintf(writer, `{"service":"herdr.dir","provider":"cloudflare-quick","endpoint":"http://lease.example.test",`+
			`"generation":7,"issuedAt":%d,"expiresAt":%d,"health":"healthy","candidates":[]}`,
			now.UnixMilli(), now.Add(10*time.Minute).UnixMilli())
	}))
	t.Cleanup(directory.Close)
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "egress.json", fmt.Sprintf(`{
  "directoryUrl": %q,
  "gadgetId": "resolver-c",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`, directory.URL))
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	stdout := &safeBuffer{}
	stderr := &safeBuffer{}
	result := make(chan int, 1)
	go func() {
		result <- runContext(
			ctx,
			[]string{"--config", configPath, "local-proxy", "--listen", "127.0.0.1:0", "--suffix", ".dir"},
			egressProxyEnv("http://proxyuser:proxysecret@"+proxy.Listener.Addr().String()),
			stdout,
			stderr)
	}()
	proxyAddress := waitForListeningAddress(t, stdout)
	client := &http.Client{
		Timeout: 5 * time.Second,
		Transport: &http.Transport{
			Proxy:             nil,
			DisableKeepAlives: true,
			DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
				return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, network, proxyAddress)
			},
		},
	}
	response, err := client.Get("http://herdr.dir/through-egress")
	if err != nil {
		t.Fatalf("request through local-proxy: %v; stderr: %s", err, stderr.String())
	}
	body, err := io.ReadAll(response.Body)
	response.Body.Close()
	if err != nil {
		t.Fatalf("read response: %v", err)
	}
	if string(body) != "cli-egress-origin" {
		t.Fatalf("body = %q, want cli-egress-origin", body)
	}
	if len(proxy.Requests()) != 2 {
		t.Fatalf("proxy CONNECT requests = %+v, want probe and forward", proxy.Requests())
	}
	cancel()
	select {
	case code := <-result:
		if code != 0 {
			t.Fatalf("local-proxy exit code = %d, want 0; stderr: %s", code, stderr.String())
		}
	case <-time.After(2 * time.Second):
		t.Fatal("local-proxy did not stop after cancellation")
	}
	for _, secret := range []string{"proxyuser", "proxysecret", cliToken} {
		if strings.Contains(stdout.String(), secret) || strings.Contains(stderr.String(), secret) {
			t.Fatalf("local-proxy output leaked %q", secret)
		}
	}
}

func TestRunPrintConfigEmitsEgressProxyWarningsWithoutSecrets(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxy": "http://inline-user:inline-secret@proxy.example.test:3128",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if err := os.Chmod(configPath, 0o644); err != nil {
		t.Fatalf("chmod config: %v", err)
	}
	var stdout, stderr bytes.Buffer
	code := run([]string{"--config", configPath, "--print-config"}, egressProxyEnv(""), &stdout, &stderr)
	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	combined := stdout.String() + stderr.String()
	for _, secret := range []string{"inline-user", "inline-secret", cliToken} {
		if strings.Contains(combined, secret) {
			t.Fatalf("output leaked %q:\nstdout: %s\nstderr: %s", secret, stdout.String(), stderr.String())
		}
	}
	if !strings.Contains(stderr.String(), "warning:") ||
		!strings.Contains(stderr.String(), "PHONE_ROUTER_EGRESS_PROXY") ||
		!strings.Contains(stderr.String(), "egressProxyFile") {
		t.Fatalf("stderr = %q, want credential guidance warning", stderr.String())
	}
}

func TestAllCLIModesPrintConfigWarningsWithoutSecrets(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxy": "http://inline-user:inline-secret@proxy.example.test:3128",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if err := os.Chmod(configPath, 0o644); err != nil {
		t.Fatalf("chmod config: %v", err)
	}
	resolverConfigPath := writeCLIFile(t, dir, "resolver.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxy": "http://inline-user:inline-secret@proxy.example.test:3128",
  "resolver": {"listen": "127.0.0.1:5353", "suffix": "dir", "upstream": "127.0.0.1:53"}
}`)
	if err := os.Chmod(resolverConfigPath, 0o644); err != nil {
		t.Fatalf("chmod resolver config: %v", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	cases := []struct {
		name string
		args []string
	}{
		{"print-config", []string{"--config", configPath, "--print-config"}},
		{"resolve", []string{"--config", configPath, "resolve", "herdr"}},
		{"ssh-proxy", []string{"--config", configPath, "ssh-proxy", "herdr"}},
		{"local-proxy", []string{"--config", configPath, "local-proxy", "--listen", "0.0.0.0:8080"}},
		{"resolver", []string{"--config", resolverConfigPath, "resolver"}},
		{"daemon", []string{"--config", configPath, "daemon", "--cache", filepath.Join(dir, "cache.json")}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			var stdout, stderr bytes.Buffer
			runContext(ctx, tc.args, egressProxyEnv(""), &stdout, &stderr)
			if !strings.Contains(stderr.String(), "warning:") ||
				!strings.Contains(stderr.String(), "PHONE_ROUTER_EGRESS_PROXY") {
				t.Fatalf("stderr = %q, want config warning on %s", stderr.String(), tc.name)
			}
			combined := stdout.String() + stderr.String()
			for _, secret := range []string{"inline-user", "inline-secret", cliToken} {
				if strings.Contains(combined, secret) {
					t.Fatalf("%s output leaked %q: %s", tc.name, secret, combined)
				}
			}
		})
	}
}

func TestLocalProxyConfigWiresPerServiceRewriteHost(t *testing.T) {
	cfg := config.Config{
		Services: []config.Service{
			{Name: "demo", RewriteHost: true},
			{Name: "plain"},
		},
	}
	built := localProxyConfig(cfg, "127.0.0.1:0", ".dir", false, fakeServiceResolver{}, nil, nil)
	if !built.ServiceRewriteHost["demo"] || built.ServiceRewriteHost["plain"] {
		t.Fatalf("ServiceRewriteHost = %v, want only demo from config", built.ServiceRewriteHost)
	}
	global := localProxyConfig(cfg, "127.0.0.1:0", ".dir", true, fakeServiceResolver{}, nil, nil)
	if !global.RewriteHost {
		t.Fatal("global RewriteHost flag was not wired")
	}
}

type fakeServiceResolver struct{}

func (fakeServiceResolver) LookupContext(context.Context, string) (resolve.Lookup, error) {
	return resolve.Lookup{}, nil
}
