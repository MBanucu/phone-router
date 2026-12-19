package config_test

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
)

const testToken = "agent-secret-token"

func validConfigJSON() string {
	return `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "services": [
    {"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"},
    {"name": "ssh", "localPort": 22, "provider": "pinggy"}
  ]
}`
}

func writeFile(t *testing.T, dir, name, contents string) string {
	t.Helper()
	path := filepath.Join(dir, name)
	if err := os.WriteFile(path, []byte(contents), 0o600); err != nil {
		t.Fatalf("write %s: %v", name, err)
	}
	return path
}

func envWithToken(token string) func(string) string {
	return func(name string) string {
		if name == config.TokenEnv {
			return token
		}
		return ""
	}
}

func emptyEnv(string) string { return "" }

func TestLoadAcceptsValidConfigWithEnvToken(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", validConfigJSON())

	cfg, err := config.Load(path, envWithToken(testToken))
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if cfg.DirectoryURL != "https://router.example.test" {
		t.Errorf("DirectoryURL = %q", cfg.DirectoryURL)
	}
	if cfg.GadgetID != "laptop-1" {
		t.Errorf("GadgetID = %q", cfg.GadgetID)
	}
	if string(cfg.Token) != testToken {
		t.Errorf("token was not loaded from %s", config.TokenEnv)
	}
	if len(cfg.Services) != 2 {
		t.Fatalf("len(Services) = %d, want 2", len(cfg.Services))
	}
	if cfg.Services[0].Name != "herdr" || cfg.Services[0].LocalPort != 7681 || cfg.Services[0].Provider != "cloudflare-quick" {
		t.Errorf("first service = %+v", cfg.Services[0])
	}
	if cfg.Services[1].Name != "ssh" || cfg.Services[1].LocalPort != 22 || cfg.Services[1].Provider != "pinggy" {
		t.Errorf("second service = %+v", cfg.Services[1])
	}
}

func TestLoadAcceptsPinggyTCPServiceAndRejectsUnsupportedProtocols(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "termux",
  "services": [
    {"name": "herdr", "localPort": 7684, "provider": "pinggy"},
    {"name": "ssh-termux", "localPort": 8022, "provider": "pinggy", "protocol": "tcp"}
  ]
}`)
	cfg, err := config.Load(path, envWithToken(testToken))
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if cfg.Services[1].Name != "ssh-termux" || cfg.Services[1].Protocol != "tcp" {
		t.Errorf("tcp service = %+v", cfg.Services[1])
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON returned error: %v", err)
	}
	if !strings.Contains(string(redacted), `"protocol": "tcp"`) {
		t.Errorf("redacted config is missing protocol:\n%s", redacted)
	}

	invalid := []struct {
		name    string
		service string
	}{
		{"unknown protocol", `{"name":"ssh","localPort":22,"provider":"pinggy","protocol":"udp"}`},
		{"tcp on http-only provider", `{"name":"ssh","localPort":22,"provider":"cloudflare-quick","protocol":"tcp"}`},
	}
	for _, tc := range invalid {
		t.Run(tc.name, func(t *testing.T) {
			badPath := writeFile(t, dir, "bad.json", `{"directoryUrl":"https://router.example.test","gadgetId":"termux","services":[`+tc.service+`]}`)
			if _, err := config.Load(badPath, envWithToken(testToken)); err == nil {
				t.Fatal("Load unexpectedly accepted unsupported protocol")
			}
		})
	}
}

func TestLoadAcceptsTokenFromRelativeTokenFile(t *testing.T) {
	dir := t.TempDir()
	writeFile(t, dir, "agent.token", testToken+"\n")
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test/",
  "gadgetId": "laptop-1",
  "tokenFile": "agent.token",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)

	cfg, err := config.Load(path, emptyEnv)
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if string(cfg.Token) != testToken {
		t.Errorf("token was not loaded from relative tokenFile")
	}
	if cfg.DirectoryURL != "https://router.example.test" {
		t.Errorf("DirectoryURL = %q, want trailing slash normalized", cfg.DirectoryURL)
	}
}

func TestRedactedJSONNeverContainsToken(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", validConfigJSON())

	cfg, err := config.Load(path, envWithToken(testToken))
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON returned error: %v", err)
	}
	output := string(redacted)
	if strings.Contains(output, testToken) {
		t.Fatalf("redacted config leaked the token:\n%s", output)
	}
	if !strings.Contains(output, `"token": "[REDACTED]"`) {
		t.Errorf("redacted config does not show the redacted token marker:\n%s", output)
	}
	if !strings.Contains(output, `"directoryUrl": "https://router.example.test"`) {
		t.Errorf("redacted config is missing directoryUrl:\n%s", output)
	}
	if !strings.Contains(output, `"name": "herdr"`) {
		t.Errorf("redacted config is missing services:\n%s", output)
	}
}

func TestLoadRejectsInvalidInputFailClosed(t *testing.T) {
	dir := t.TempDir()
	writeFile(t, dir, "empty.token", "")
	writeFile(t, dir, "valid.token", testToken+"\n")
	base := validConfigJSON()

	cases := []struct {
		name   string
		config string
		env    string
	}{
		{"empty file", "", testToken},
		{"malformed json", `{"directoryUrl":`, testToken},
		{"non-object json", `[]`, testToken},
		{"unknown top-level field", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","token":"inline","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"duplicate key", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","gadgetId":"other","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"trailing json", base + `{}`, testToken},
		{"missing directory url", `{"gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"http scheme rejected for public host", `{"directoryUrl":"http://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"url with path", `{"directoryUrl":"https://router.example.test/api","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"url with userinfo", `{"directoryUrl":"https://user@router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"url with query", `{"directoryUrl":"https://router.example.test?x=1","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"url with bad port", `{"directoryUrl":"https://router.example.test:70000","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"missing gadget id", `{"directoryUrl":"https://router.example.test","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"invalid gadget id", `{"directoryUrl":"https://router.example.test","gadgetId":"bad/id","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"missing services", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop"}`, testToken},
		{"empty services", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[]}`, testToken},
		{"invalid service name", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"bad name","localPort":7681,"provider":"cloudflare-quick"}]}`, testToken},
		{"duplicate service", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"},{"name":"herdr","localPort":7682,"provider":"pinggy"}]}`, testToken},
		{"local port zero", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":0,"provider":"cloudflare-quick"}]}`, testToken},
		{"local port too high", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":70000,"provider":"cloudflare-quick"}]}`, testToken},
		{"local port fraction", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681.5,"provider":"cloudflare-quick"}]}`, testToken},
		{"auto provider", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"auto"}]}`, testToken},
		{"unknown provider", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"made-up"}]}`, testToken},
		{"unknown service field", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick","extra":true}]}`, testToken},
		{"missing token", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, ""},
		{"token with whitespace", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, "bad token"},
		{"missing token file", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","tokenFile":"missing.token","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, ""},
		{"empty token file", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","tokenFile":"empty.token","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, ""},
		{"valid token file referenced", `{"directoryUrl":"https://router.example.test","gadgetId":"laptop","tokenFile":"valid.token","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]}`, ""},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			path := writeFile(t, dir, "case.json", tc.config)
			env := emptyEnv
			if tc.env != "" {
				env = envWithToken(tc.env)
			}
			cfg, err := config.Load(path, env)
			if tc.name == "valid token file referenced" {
				if err != nil {
					t.Fatalf("Load returned error: %v", err)
				}
				if string(cfg.Token) != testToken {
					t.Errorf("token = %q", cfg.Token)
				}
				return
			}
			if err == nil {
				t.Fatalf("Load unexpectedly accepted invalid config: %+v", cfg)
			}
		})
	}
}

func TestLoadRejectsMissingConfigFile(t *testing.T) {
	if _, err := config.Load(filepath.Join(t.TempDir(), "missing.json"), emptyEnv); err == nil {
		t.Fatal("Load unexpectedly accepted a missing config file")
	}
}

func TestLoadErrorsDoNotLeakInvalidToken(t *testing.T) {
	dir := t.TempDir()
	secret := "do-not-echo-this-token value"
	path := writeFile(t, dir, "agent.json", validConfigJSON())

	_, err := config.Load(path, envWithToken(secret))
	if err == nil {
		t.Fatal("Load unexpectedly accepted an invalid token")
	}
	if strings.Contains(err.Error(), secret) || strings.Contains(err.Error(), "do-not-echo-this-token") {
		t.Fatalf("Load error leaked the token: %v", err)
	}
}

func TestLoadAcceptsRegistrarConfigAndRedactsAPIKey(t *testing.T) {
	dir := t.TempDir()
	writeFile(t, dir, "registrar.key", "registrar-secret\n")
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "tokenFile": "agent.token",
  "registrar": {
    "hostname": "Domain-Register.DIR",
    "dnsListen": "127.0.0.1:5353",
    "apiListen": "127.0.0.1:8088",
    "apiKeyFile": "registrar.key"
  },
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	writeFile(t, dir, "agent.token", testToken)

	cfg, err := config.Load(path, emptyEnv)
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if cfg.Registrar == nil {
		t.Fatal("Registrar = nil, want parsed registrar config")
	}
	if cfg.Registrar.Hostname != "domain-register.dir" {
		t.Errorf("Registrar.Hostname = %q, want normalized lowercase", cfg.Registrar.Hostname)
	}
	if cfg.Registrar.DNSListen != "127.0.0.1:5353" || cfg.Registrar.APIListen != "127.0.0.1:8088" {
		t.Errorf("Registrar listens = %q %q", cfg.Registrar.DNSListen, cfg.Registrar.APIListen)
	}
	if string(cfg.Registrar.APIKey) != "registrar-secret" {
		t.Errorf("Registrar.APIKey was not loaded from apiKeyFile")
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON returned error: %v", err)
	}
	output := string(redacted)
	if strings.Contains(output, "registrar-secret") || strings.Contains(output, testToken) {
		t.Fatalf("redacted config leaked a secret:\n%s", output)
	}
	if !strings.Contains(output, `"hostname": "domain-register.dir"`) ||
		!strings.Contains(output, `"apiKey": "[REDACTED]"`) {
		t.Errorf("redacted config missing registrar or redaction:\n%s", output)
	}
}

func TestLoadRejectsInvalidRegistrarConfigFailClosed(t *testing.T) {
	dir := t.TempDir()
	writeFile(t, dir, "good.key", "registrar-secret\n")
	writeFile(t, dir, "empty.key", "")
	base := `"directoryUrl":"https://router.example.test","gadgetId":"laptop-1","tokenFile":"agent.token","services":[{"name":"herdr","localPort":7681,"provider":"cloudflare-quick"}]`
	writeFile(t, dir, "agent.token", testToken)

	cases := []struct {
		name      string
		registrar string
		env       string
	}{
		{"invalid hostname", `{"hostname":"bad host","dnsListen":"127.0.0.1:5353","apiListen":"127.0.0.1:8088","apiKeyFile":"good.key"}`, ""},
		{"wildcard hostname", `{"hostname":"*.dir","dnsListen":"127.0.0.1:5353","apiListen":"127.0.0.1:8088","apiKeyFile":"good.key"}`, ""},
		{"non-loopback dns", `{"hostname":"domain-register.dir","dnsListen":"0.0.0.0:53","apiListen":"127.0.0.1:8088","apiKeyFile":"good.key"}`, ""},
		{"non-loopback api", `{"hostname":"domain-register.dir","dnsListen":"127.0.0.1:5353","apiListen":"192.168.1.2:8088","apiKeyFile":"good.key"}`, ""},
		{"port zero", `{"hostname":"domain-register.dir","dnsListen":"127.0.0.1:0","apiListen":"127.0.0.1:8088","apiKeyFile":"good.key"}`, ""},
		{"missing dns listen", `{"hostname":"domain-register.dir","apiListen":"127.0.0.1:8088","apiKeyFile":"good.key"}`, ""},
		{"missing api key file", `{"hostname":"domain-register.dir","dnsListen":"127.0.0.1:5353","apiListen":"127.0.0.1:8088"}`, ""},
		{"empty api key file", `{"hostname":"domain-register.dir","dnsListen":"127.0.0.1:5353","apiListen":"127.0.0.1:8088","apiKeyFile":"empty.key"}`, ""},
		{"missing api key file path", `{"hostname":"domain-register.dir","dnsListen":"127.0.0.1:5353","apiListen":"127.0.0.1:8088","apiKeyFile":"missing.key"}`, ""},
		{"leading dot hostname", `{"hostname":".domain-register.dir","dnsListen":"127.0.0.1:5353","apiListen":"127.0.0.1:8088","apiKeyFile":"good.key"}`, ""},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			path := writeFile(t, dir, "bad-registrar.json",
				`{`+base+`,"registrar":`+tc.registrar+`}`)
			if _, err := config.Load(path, emptyEnv); err == nil {
				t.Fatal("Load unexpectedly accepted invalid registrar config")
			}
		})
	}

	path := writeFile(t, dir, "good-env.json", `{`+base+`,"registrar":{"hostname":"domain-register.dir","dnsListen":"127.0.0.1:5353","apiListen":"127.0.0.1:8088"}}`)
	cfg, err := config.Load(path, func(name string) string {
		if name == config.RegistrarKeyEnv {
			return "registrar-env-secret"
		}
		if name == config.TokenEnv {
			return testToken
		}
		return ""
	})
	if err != nil {
		t.Fatalf("Load with registrar env key returned error: %v", err)
	}
	if cfg.Registrar == nil || string(cfg.Registrar.APIKey) != "registrar-env-secret" {
		t.Fatalf("Registrar env key not loaded: %+v", cfg.Registrar)
	}
}
