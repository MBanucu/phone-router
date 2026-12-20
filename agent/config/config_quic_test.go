package config_test

import (
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
)

func TestLoadAcceptsQuicConfig(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "quic": {
    "mode": "require",
    "listen": "127.0.0.1:443",
    "certFile": "/etc/phone-router/quic.pem",
    "keyFile": "/etc/phone-router/quic.key"
  },
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	cfg, err := config.Load(path, envWithToken(testToken))
	if err != nil {
		t.Fatalf("Load returned error: %v", err)
	}
	if cfg.Quic == nil {
		t.Fatal("Quic is nil")
	}
	if cfg.Quic.Mode != "require" {
		t.Errorf("Mode = %q", cfg.Quic.Mode)
	}
	if cfg.Quic.Listen != "127.0.0.1:443" {
		t.Errorf("Listen = %q", cfg.Quic.Listen)
	}
	if cfg.Quic.CertFile != "/etc/phone-router/quic.pem" || cfg.Quic.KeyFile != "/etc/phone-router/quic.key" {
		t.Errorf("cert/key = %q %q", cfg.Quic.CertFile, cfg.Quic.KeyFile)
	}
	redacted, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON: %v", err)
	}
	output := string(redacted)
	if !strings.Contains(output, `"mode": "require"`) {
		t.Errorf("redacted config missing quic mode:\n%s", output)
	}
	if !strings.Contains(output, `"certFile": "/etc/phone-router/quic.pem"`) {
		t.Errorf("redacted config missing certFile path:\n%s", output)
	}
}

func TestLoadRejectsInvalidQuicMode(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "quic": {"mode": "fast"},
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if _, err := config.Load(path, envWithToken(testToken)); err == nil {
		t.Fatal("Load unexpectedly accepted invalid quic mode")
	}
}

func TestLoadRejectsQuicCertKeyMismatch(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "quic": {"certFile": "/tmp/cert.pem"},
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if _, err := config.Load(path, envWithToken(testToken)); err == nil {
		t.Fatal("Load unexpectedly accepted mismatched cert/key")
	}
}

func TestLoadRejectsQuicListenWithoutCert(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "quic": {"listen": "127.0.0.1:443"},
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if _, err := config.Load(path, envWithToken(testToken)); err == nil {
		t.Fatal("Load unexpectedly accepted listen without cert/key")
	}
}

func TestLoadRejectsUnknownQuicField(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "quic": {"mode": "auto", "extra": true},
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	if _, err := config.Load(path, envWithToken(testToken)); err == nil {
		t.Fatal("Load unexpectedly accepted unknown quic field")
	}
}
