package config_test

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
)

func envWith(overrides map[string]string, token string) func(string) string {
	return func(name string) string {
		if value, ok := overrides[name]; ok {
			return value
		}
		if name == config.TokenEnv {
			return token
		}
		return ""
	}
}

func TestLoadEgressProxyFromConfigAndEnvWithRedaction(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxy": "http://file-user:file-secret@file-proxy.example.test:3128",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)

	cfg, err := config.Load(path, envWith(map[string]string{
		config.EgressProxyEnv: "http://env-user:env-secret@env-proxy.example.test:8080",
		"NO_PROXY":            "localhost, .internal.test",
	}, testToken))
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if cfg.EgressProxy != "http://env-user:env-secret@env-proxy.example.test:8080" {
		t.Errorf("EgressProxy = %q, want env override normalized", cfg.EgressProxy)
	}
	if cfg.NoProxy != "" {
		t.Errorf("NoProxy = %q, want NO_PROXY environment ignored in favor of explicit config noProxy", cfg.NoProxy)
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON returned error: %v", err)
	}
	output := string(redacted)
	for _, secret := range []string{"env-user", "env-secret", "file-user", "file-secret", testToken} {
		if strings.Contains(output, secret) {
			t.Fatalf("redacted config leaked %q:\n%s", secret, output)
		}
	}
	if !strings.Contains(output, `"egressProxy"`) ||
		!strings.Contains(output, `env-proxy.example.test:8080`) {
		t.Errorf("redacted config missing redacted egress proxy:\n%s", output)
	}

	lowerNoProxy, err := config.Load(path, envWith(map[string]string{
		"no_proxy": "lower.example.test",
	}, testToken))
	if err != nil {
		t.Fatalf("Load with lowercase no_proxy returned error: %v", err)
	}
	if lowerNoProxy.NoProxy != "" {
		t.Errorf("NoProxy = %q, want lowercase no_proxy environment ignored", lowerNoProxy.NoProxy)
	}
	if lowerNoProxy.EgressProxy != "http://file-user:file-secret@file-proxy.example.test:3128" {
		t.Errorf("EgressProxy = %q, want config value", lowerNoProxy.EgressProxy)
	}
}

func TestLoadRejectsInvalidEgressProxyFailClosedWithoutLeakingSecrets(t *testing.T) {
	dir := t.TempDir()
	base := `{"directoryUrl":"https://router.example.test","gadgetId":"resolver-c",` +
		`"services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`
	cases := []struct {
		name   string
		config string
		env    string
	}{
		{"socks scheme config", `{"egressProxy":"socks5://proxy.example.test:1080"}`, ""},
		{"missing host", `{"egressProxy":"http://user:topsecret@"}`, ""},
		{"path rejected", `{"egressProxy":"http://proxy.example.test:3128/path"}`, ""},
		{"query rejected", `{"egressProxy":"http://proxy.example.test:3128?x=1"}`, ""},
		{"control char rejected", `{"egressProxy":"http://proxy.example.test:3128\r\nX: y"}`, ""},
		{"invalid env url", "", "http://user:envsecret@:8080"},
		{"invalid env scheme", "", "socks5://user:envsecret@proxy.example.test:1080"},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			document := base
			if tc.config != "" {
				document = strings.TrimSuffix(base, "}") + "," + strings.TrimSuffix(strings.TrimPrefix(tc.config, "{"), "}") + "}"
			}
			path := writeFile(t, dir, "bad-egress.json", document)
			env := envWith(map[string]string{config.EgressProxyEnv: tc.env}, testToken)
			if tc.env == "" {
				env = envWith(nil, testToken)
			}
			_, err := config.Load(path, env)
			if err == nil {
				t.Fatal("Load unexpectedly accepted invalid egressProxy")
			}
			for _, secret := range []string{"topsecret", "envsecret", "user"} {
				if strings.Contains(err.Error(), secret) {
					t.Fatalf("Load error leaked %q: %v", secret, err)
				}
			}
		})
	}
}

func TestLoadEgressProxyFileNoProxyAndPermissionWarnings(t *testing.T) {
	dir := t.TempDir()
	proxyPath := writeFile(t, dir, "proxy.url", "http://file-user:file-secret@file-proxy.example.test:3128\n")
	if err := os.Chmod(proxyPath, 0o600); err != nil {
		t.Fatalf("chmod proxy file: %v", err)
	}
	configPath := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxyFile": "proxy.url",
  "noProxy": "localhost, .internal.test",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if err := os.Chmod(configPath, 0o600); err != nil {
		t.Fatalf("chmod config: %v", err)
	}
	cfg, err := config.Load(configPath, envWith(nil, testToken))
	if err != nil {
		t.Fatalf("Load egressProxyFile returned error: %v", err)
	}
	if cfg.EgressProxy != "http://file-user:file-secret@file-proxy.example.test:3128" {
		t.Errorf("EgressProxy = %q, want file value without trailing newline", cfg.EgressProxy)
	}
	if cfg.NoProxy != "localhost, .internal.test" {
		t.Errorf("NoProxy = %q, want explicit config noProxy", cfg.NoProxy)
	}
	if len(cfg.Warnings) != 0 {
		t.Errorf("Warnings = %v, want none for 0600 config and proxy file", cfg.Warnings)
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON: %v", err)
	}
	output := string(redacted)
	for _, secret := range []string{"file-user", "file-secret", testToken} {
		if strings.Contains(output, secret) {
			t.Fatalf("redacted config leaked %q:\n%s", secret, output)
		}
	}
	if !strings.Contains(output, `"noProxy": "localhost, .internal.test"`) ||
		!strings.Contains(output, `"egressProxyFile": "proxy.url"`) {
		t.Errorf("redacted config missing noProxy/egressProxyFile:\n%s", output)
	}

	if err := os.Chmod(proxyPath, 0o644); err != nil {
		t.Fatalf("chmod proxy file wide: %v", err)
	}
	wide, err := config.Load(configPath, envWith(nil, testToken))
	if err != nil {
		t.Fatalf("Load wide proxy file returned error: %v", err)
	}
	if len(wide.Warnings) == 0 {
		t.Fatal("Load with group/world-readable egressProxyFile returned no permission warning")
	}
	warning := strings.Join(wide.Warnings, "\n")
	if !strings.Contains(warning, "proxy.url") || !strings.Contains(warning, "0600") {
		t.Errorf("permission warning = %q, want file name and 0600 guidance", warning)
	}
	for _, secret := range []string{"file-user", "file-secret", "proxy-pass"} {
		if strings.Contains(warning, secret) {
			t.Fatalf("permission warning leaked %q: %s", secret, warning)
		}
	}
}

func TestLoadWarnsForPlaintextConfigCredentialsAndConflictingFields(t *testing.T) {
	dir := t.TempDir()
	configPath := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxy": "http://inline-user:inline-secret@proxy.example.test:3128",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if err := os.Chmod(configPath, 0o644); err != nil {
		t.Fatalf("chmod config wide: %v", err)
	}
	cfg, err := config.Load(configPath, envWith(nil, testToken))
	if err != nil {
		t.Fatalf("Load inline credentials: %v", err)
	}
	if len(cfg.Warnings) == 0 {
		t.Fatal("Load inline config credentials returned no warning")
	}
	warning := strings.Join(cfg.Warnings, "\n")
	for _, want := range []string{"PHONE_ROUTER_EGRESS_PROXY", "egressProxyFile", "0600"} {
		if !strings.Contains(warning, want) {
			t.Errorf("warning = %q, want %q", warning, want)
		}
	}
	for _, secret := range []string{"inline-user", "inline-secret"} {
		if strings.Contains(warning, secret) {
			t.Fatalf("warning leaked %q: %s", secret, warning)
		}
	}
	envCfg, err := config.Load(configPath, envWith(map[string]string{
		config.EgressProxyEnv: "http://env-user:env-secret@proxy.example.test:3128",
	}, testToken))
	if err != nil {
		t.Fatalf("Load env override: %v", err)
	}
	if len(envCfg.Warnings) == 0 {
		t.Fatal("Load with env override returned no warning")
	}
	overrideWarning := strings.Join(envCfg.Warnings, "\n")
	if !strings.Contains(overrideWarning, "PHONE_ROUTER_EGRESS_PROXY") ||
		!strings.Contains(overrideWarning, "override") {
		t.Errorf("override warning = %q, want env override notice", overrideWarning)
	}
	for _, secret := range []string{"env-user", "env-secret", "inline-user", "inline-secret"} {
		if strings.Contains(overrideWarning, secret) {
			t.Fatalf("override warning leaked %q: %s", secret, overrideWarning)
		}
	}

	conflictPath := writeFile(t, dir, "conflict.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxy": "http://proxy.example.test:3128",
  "egressProxyFile": "proxy.url",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if _, err := config.Load(conflictPath, envWith(nil, testToken)); err == nil {
		t.Fatal("Load accepted both egressProxy and egressProxyFile")
	}
}

func TestLoadKeepsConfigNoProxyAndIgnoresEnvironment(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "noProxy": "config.example.test",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	cfg, err := config.Load(path, envWith(map[string]string{"NO_PROXY": "env.example.test"}, testToken))
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if cfg.NoProxy != "config.example.test" {
		t.Errorf("NoProxy = %q, want explicit config noProxy", cfg.NoProxy)
	}
}

func TestLoadRejectsSymlinkEgressProxyFile(t *testing.T) {
	dir := t.TempDir()
	target := writeFile(t, dir, "real-proxy.url", "http://proxy.example.test:3128\n")
	if err := os.Chmod(target, 0o600); err != nil {
		t.Fatalf("chmod target: %v", err)
	}
	link := filepath.Join(dir, "proxy.url")
	if err := os.Symlink(target, link); err != nil {
		t.Skipf("symlink unsupported: %v", err)
	}
	configPath := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "egressProxyFile": "proxy.url",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if err := os.Chmod(configPath, 0o600); err != nil {
		t.Fatalf("chmod config: %v", err)
	}
	_, err := config.Load(configPath, envWith(nil, testToken))
	if err == nil {
		t.Fatal("Load accepted a symlinked egressProxyFile")
	}
	if !strings.Contains(err.Error(), "symlink") && !strings.Contains(err.Error(), "regular") {
		t.Errorf("symlink error = %v, want symlink/regular rejection", err)
	}
}

func TestLoadAcceptsPerServiceUpstreamHostMode(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "services": [
    {"name": "demo", "localPort": 7681, "provider": "pinggy", "upstreamHostMode": "endpoint"},
    {"name": "plain", "localPort": 7682, "provider": "pinggy"},
    {"name": "vhost", "localPort": 7683, "provider": "pinggy", "upstreamHostMode": "preserve"}
  ]
}`)
	cfg, err := config.Load(path, envWith(nil, testToken))
	if err != nil {
		t.Fatalf("Load: %v", err)
	}
	if len(cfg.Services) != 3 {
		t.Fatalf("Services = %+v, want three services", cfg.Services)
	}
	if cfg.Services[0].EffectiveUpstreamHostMode() != config.UpstreamHostModeEndpoint {
		t.Fatalf("demo mode = %q, want endpoint", cfg.Services[0].EffectiveUpstreamHostMode())
	}
	if cfg.Services[1].EffectiveUpstreamHostMode() != config.UpstreamHostModePreserve {
		t.Fatalf("plain mode = %q, want preserve by default", cfg.Services[1].EffectiveUpstreamHostMode())
	}
	if cfg.Services[2].EffectiveUpstreamHostMode() != config.UpstreamHostModePreserve {
		t.Fatalf("vhost mode = %q, want preserve", cfg.Services[2].EffectiveUpstreamHostMode())
	}
}

func TestLoadRejectsUnknownUpstreamHostMode(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "services": [
    {"name": "demo", "localPort": 7681, "provider": "pinggy", "upstreamHostMode": "host"}
  ]
}`)
	_, err := config.Load(path, envWith(nil, testToken))
	if err == nil {
		t.Fatal("Load accepted unknown upstreamHostMode")
	}
	for _, want := range []string{"upstreamHostMode", config.UpstreamHostModePreserve, config.UpstreamHostModeEndpoint} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("error = %v, want it to mention %q", err, want)
		}
	}
}

func TestLoadRejectsRemovedRewriteHostField(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "services": [
    {"name": "demo", "localPort": 7681, "provider": "pinggy", "rewriteHost": true}
  ]
}`)
	_, err := config.Load(path, envWith(nil, testToken))
	if err == nil {
		t.Fatal("Load accepted the removed rewriteHost field")
	}
	if !strings.Contains(err.Error(), "rewriteHost") {
		t.Errorf("error = %v, want unknown rewriteHost field", err)
	}
}
