package tunnel_test

import (
	"testing"

	"github.com/MBanucu/phone-router/agent/tunnel"
)

func TestValidateAddressAcceptsServerAddressShapes(t *testing.T) {
	valid := []string{
		"https://alpha.trycloudflare.com",
		"http://127.0.0.1:8080",
		"https://host.example.test:8443",
		"tcp://host.example.test:443",
		"tcp://[::1]:22",
		"host.example.test:9000",
		"http://host_name.example.test",
	}
	for _, address := range valid {
		if err := tunnel.ValidateAddress(address, "endpoint"); err != nil {
			t.Errorf("ValidateAddress(%q) returned error: %v", address, err)
		}
	}
}

func TestValidateAddressRejectsUnsafeOrMalformedInput(t *testing.T) {
	invalid := []string{
		"",
		"   ",
		"https://host.example.test/",
		"https://host.example.test/path",
		"https://host.example.test?query=1",
		"https://host.example.test#fragment",
		"https://user@host.example.test",
		"https://host.example.test\\path",
		"https://host example.test",
		"https://host.example.test\n",
		"ftp://host.example.test",
		"https://",
		"https://.example.test",
		"https://-bad.example.test",
		"https://bad-.example.test",
		"https://bad..example.test",
		"https://host.example.test:0",
		"https://host.example.test:65536",
		"https://host.example.test:abc",
		"tcp://host.example.test",
		"host.example.test",
		"host.example.test:",
		"tcp://[::1]",
		"tcp://[zz::1]:22",
	}
	for _, address := range invalid {
		if err := tunnel.ValidateAddress(address, "endpoint"); err == nil {
			t.Errorf("ValidateAddress(%q) unexpectedly accepted unsafe address", address)
		}
	}
	if err := tunnel.ValidateAddress("https://host.example.test", ""); err == nil {
		t.Error("ValidateAddress accepted an empty field name")
	}
}
