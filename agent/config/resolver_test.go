package config_test

import (
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
)

func TestLoadAcceptsResolverConfigWithoutServicesAndNormalizes(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "resolver.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "resolver": {
    "listen": "127.0.0.1:5353",
    "suffix": ".Dir.",
    "upstream": "1.1.1.1:53"
  }
}`)

	cfg, err := config.Load(path, envWithToken(testToken))
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if cfg.Resolver == nil {
		t.Fatal("Resolver config is nil")
	}
	if cfg.Resolver.Suffix != "dir" {
		t.Errorf("Suffix = %q, want normalized %q", cfg.Resolver.Suffix, "dir")
	}
	if cfg.Resolver.Answer != "127.0.0.1" {
		t.Errorf("Answer = %q, want default 127.0.0.1", cfg.Resolver.Answer)
	}
	if len(cfg.Services) != 0 {
		t.Errorf("Services = %+v, want empty for resolver-only config", cfg.Services)
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON returned error: %v", err)
	}
	output := string(redacted)
	if strings.Contains(output, testToken) {
		t.Fatalf("redacted config leaked the token:\n%s", output)
	}
	if !strings.Contains(output, `"resolver"`) || !strings.Contains(output, `"suffix": "dir"`) {
		t.Errorf("redacted config is missing the resolver block:\n%s", output)
	}
}

func TestLoadRejectsInvalidResolverConfigFailClosed(t *testing.T) {
	dir := t.TempDir()
	cases := []struct {
		name     string
		resolver string
	}{
		{"wildcard listen", `{"listen":"0.0.0.0:5353","suffix":"dir","upstream":"1.1.1.1:53"}`},
		{"public listen", `{"listen":"192.168.1.5:5353","suffix":"dir","upstream":"1.1.1.1:53"}`},
		{"missing listen port", `{"listen":"127.0.0.1","suffix":"dir","upstream":"1.1.1.1:53"}`},
		{"zero listen port", `{"listen":"127.0.0.1:0","suffix":"dir","upstream":"1.1.1.1:53"}`},
		{"missing suffix", `{"listen":"127.0.0.1:5353","suffix":"","upstream":"1.1.1.1:53"}`},
		{"invalid suffix", `{"listen":"127.0.0.1:5353","suffix":"bad suffix","upstream":"1.1.1.1:53"}`},
		{"suffix label leading hyphen", `{"listen":"127.0.0.1:5353","suffix":"-bad.dir","upstream":"1.1.1.1:53"}`},
		{"missing upstream", `{"listen":"127.0.0.1:5353","suffix":"dir","upstream":""}`},
		{"upstream without port", `{"listen":"127.0.0.1:5353","suffix":"dir","upstream":"1.1.1.1"}`},
		{"upstream bad port", `{"listen":"127.0.0.1:5353","suffix":"dir","upstream":"1.1.1.1:99999"}`},
		{"upstream control characters", `{"listen":"127.0.0.1:5353","suffix":"dir","upstream":"1.1.1.1:53\r\n"}`},
		{"answer not an IP", `{"listen":"127.0.0.1:5353","suffix":"dir","upstream":"1.1.1.1:53","answer":"localhost"}`},
		{"answer with port", `{"listen":"127.0.0.1:5353","suffix":"dir","upstream":"1.1.1.1:53","answer":"127.0.0.1:80"}`},
		{"unknown resolver field", `{"listen":"127.0.0.1:5353","suffix":"dir","upstream":"1.1.1.1:53","extra":true}`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			path := writeFile(t, dir, "bad-resolver.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "resolver": `+tc.resolver+`
}`)
			if _, err := config.Load(path, envWithToken(testToken)); err == nil {
				t.Fatal("Load unexpectedly accepted invalid resolver config")
			}
		})
	}
}
