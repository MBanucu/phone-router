package config_test

import (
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

func TestLoadEgressProxyFromConfigAndEnvWithRedactionAndNoProxy(t *testing.T) {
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
	if cfg.NoProxy != "localhost, .internal.test" {
		t.Errorf("NoProxy = %q, want NO_PROXY from environment", cfg.NoProxy)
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
	if lowerNoProxy.NoProxy != "lower.example.test" {
		t.Errorf("NoProxy = %q, want lowercase no_proxy", lowerNoProxy.NoProxy)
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
