package config_test

import (
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
)

func TestLoadAcceptsDoHUpstreamAndRejectsInvalidDoHURL(t *testing.T) {
	dir := t.TempDir()
	validPath := writeFile(t, dir, "doh.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "resolver": {
    "listen": "127.0.0.1:5353",
    "suffix": "dir",
    "upstreamDoH": "https://dns.example.test/dns-query"
  }
}`)
	cfg, err := config.Load(validPath, envWith(nil, testToken))
	if err != nil {
		t.Fatalf("Load DoH-only resolver: %v", err)
	}
	if cfg.Resolver == nil || cfg.Resolver.UpstreamDoH != "https://dns.example.test/dns-query" {
		t.Fatalf("Resolver = %+v, want upstreamDoH preserved", cfg.Resolver)
	}
	loopbackPath := writeFile(t, dir, "doh-loopback.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "resolver": {
    "listen": "127.0.0.1:5353",
    "suffix": "dir",
    "upstream": "1.1.1.1:53",
    "upstreamDoH": "http://127.0.0.1:8053/dns-query"
  }
}`)
	if _, err := config.Load(loopbackPath, envWith(nil, testToken)); err != nil {
		t.Fatalf("Load loopback DoH: %v", err)
	}
	cases := []string{
		`"upstreamDoH": "http://dns.example.test/dns-query"`,
		`"upstreamDoH": "https://user:secret@dns.example.test/dns-query"`,
		`"upstreamDoH": "https://dns.example.test"`,
		`"upstreamDoH": "https://dns.example.test/dns-query#frag"`,
		`"upstreamDoH": "https://dns.example.test/dns-query\r\nX: y"`,
	}
	for _, field := range cases {
		path := writeFile(t, dir, "bad-doh.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "resolver": {
    "listen": "127.0.0.1:5353",
    "suffix": "dir",
    `+field+`
  }
}`)
		if _, err := config.Load(path, envWith(nil, testToken)); err == nil {
			t.Errorf("Load accepted invalid DoH field %s", field)
		}
	}
}

func TestLoadRejectsPlaintextDoHToNonLoopbackHost(t *testing.T) {
	dir := t.TempDir()
	path := writeFile(t, dir, "doh-private.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "resolver-c",
  "resolver": {
    "listen": "127.0.0.1:5353",
    "suffix": "dir",
    "upstreamDoH": "http://192.168.1.10/dns-query"
  }
}`)
	if _, err := config.Load(path, envWith(nil, testToken)); err == nil {
		t.Fatal("Load accepted plaintext DoH to a non-loopback host")
	}
}
