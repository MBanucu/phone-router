package config_test

import (
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
)

func TestLoadAcceptsPublishedSSHService(t *testing.T) {
	dir := t.TempDir()
	writeFile(t, dir, "registrar.key", "registrar-secret\n")
	path := writeFile(t, dir, "ssh-publisher.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "phone-herdr",
  "registrar": {
    "hostname": "domain-register.dir",
    "dnsListen": "127.0.0.1:5353",
    "apiListen": "127.0.0.1:8088",
    "apiKeyFile": "registrar.key"
  },
  "services": [
    {"name": "ssh.dir", "localPort": 8022, "provider": "pinggy", "protocol": "tcp", "onDemand": true, "publish": true},
    {"name": "ssh-termux", "localPort": 8022, "provider": "pinggy", "protocol": "tcp"}
  ]
}`)

	cfg, err := config.Load(path, envWithToken(testToken))
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if len(cfg.Services) != 2 || !cfg.Services[0].Publish || cfg.Services[1].Publish {
		t.Fatalf("services = %+v, want only ssh.dir published", cfg.Services)
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON returned error: %v", err)
	}
	output := string(redacted)
	if !strings.Contains(output, `"name": "ssh.dir"`) || !strings.Contains(output, `"publish": true`) {
		t.Errorf("redacted config is missing published ssh.dir service:\n%s", output)
	}
	if strings.Contains(output, testToken) {
		t.Fatalf("redacted config leaked the token:\n%s", output)
	}
}

func TestLoadRejectsInvalidPublishConfiguration(t *testing.T) {
	cases := []struct {
		name    string
		service string
	}{
		{"without registrar", `{"name":"ssh.dir","localPort":8022,"provider":"pinggy","protocol":"tcp","publish":true}`},
		{"uppercase name", `{"name":"SSH.dir","localPort":8022,"provider":"pinggy","protocol":"tcp","publish":true}`},
		{"underscore name", `{"name":"ssh_dir","localPort":8022,"provider":"pinggy","protocol":"tcp","publish":true}`},
		{"single label name", `{"name":"ssh","localPort":8022,"provider":"pinggy","protocol":"tcp","publish":true}`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			dir := t.TempDir()
			writeFile(t, dir, "registrar.key", "registrar-secret\n")
			registrar := ""
			if tc.name != "without registrar" {
				registrar = `"registrar":{"hostname":"domain-register.dir","dnsListen":"127.0.0.1:5353","apiListen":"127.0.0.1:8088","apiKeyFile":"registrar.key"},`
			}
			path := writeFile(t, dir, "bad.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "phone-herdr",
  `+registrar+`
  "services": [`+tc.service+`]
}`)
			if _, err := config.Load(path, envWithToken(testToken)); err == nil {
				t.Fatal("Load unexpectedly accepted invalid publish configuration")
			}
		})
	}
}
