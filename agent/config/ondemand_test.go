package config_test

import (
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
)

func TestLoadAcceptsOnDemandService(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "ondemand.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "services": [
    {"name": "site.dir", "localPort": 8080, "provider": "cloudflare-quick", "onDemand": true},
    {"name": "herdr", "localPort": 7681, "provider": "pinggy"}
  ]
}`)

	cfg, err := config.Load(path, envWithToken(testToken))
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if len(cfg.Services) != 2 || !cfg.Services[0].OnDemand || cfg.Services[1].OnDemand {
		t.Fatalf("services = %+v, want only site.dir onDemand", cfg.Services)
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON returned error: %v", err)
	}
	output := string(redacted)
	if !strings.Contains(output, `"onDemand": true`) {
		t.Errorf("redacted config is missing service onDemand field:\n%s", output)
	}
	if strings.Contains(output, testToken) {
		t.Fatalf("redacted config leaked the token:\n%s", output)
	}
}
