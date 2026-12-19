package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestLoadTrustSettingsDefaultsBundleURLToDirectory(t *testing.T) {
	pin := "sha256:" + strings.Repeat("a", 64)
	path := filepath.Join(t.TempDir(), "agent.json")
	config := `{"directoryUrl":"https://router.example.test","trust":{"bootstrapPins":["` + pin + `"]}}`
	if err := os.WriteFile(path, []byte(config), 0o600); err != nil {
		t.Fatalf("write config: %v", err)
	}

	settings, err := LoadTrustSettings(path)
	if err != nil {
		t.Fatalf("LoadTrustSettings: %v", err)
	}
	if settings.BundleURL != "https://router.example.test/_trust/bundle" {
		t.Fatalf("bundle URL = %q, want default directory trust endpoint", settings.BundleURL)
	}
	if len(settings.BootstrapPins) != 1 || settings.BootstrapPins[0] != pin {
		t.Fatalf("bootstrap pins = %v, want [%s]", settings.BootstrapPins, pin)
	}
}

func TestLoadTrustSettingsRejectsMissingOrInvalidPins(t *testing.T) {
	for name, trust := range map[string]string{
		"missing pins":  `{"bootstrapPins":[]}`,
		"invalid pin":   `{"bootstrapPins":["sha256:not-a-pin"]}`,
		"missing block": "",
	} {
		t.Run(name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "agent.json")
			config := `{"directoryUrl":"https://router.example.test"`
			if trust != "" {
				config += `,"trust":` + trust
			}
			config += `}`
			if err := os.WriteFile(path, []byte(config), 0o600); err != nil {
				t.Fatalf("write config: %v", err)
			}
			if _, err := LoadTrustSettings(path); err == nil {
				t.Fatal("LoadTrustSettings accepted invalid trust settings")
			}
		})
	}
}

func TestLoadTrustSettingsRejectsInsecureRemoteBundleURL(t *testing.T) {
	pin := "sha256:" + strings.Repeat("b", 64)
	path := filepath.Join(t.TempDir(), "agent.json")
	config := `{"directoryUrl":"https://router.example.test","trust":{"bootstrapPins":["` + pin +
		`"],"bundleUrl":"http://router.example.test/_trust/bundle"}}`
	if err := os.WriteFile(path, []byte(config), 0o600); err != nil {
		t.Fatalf("write config: %v", err)
	}
	if _, err := LoadTrustSettings(path); err == nil {
		t.Fatal("LoadTrustSettings accepted a remote plain-HTTP bundle URL")
	}
}

func TestRedactedJSONIncludesTrustSettings(t *testing.T) {
	pin := "sha256:" + strings.Repeat("c", 64)
	cfg := Config{
		DirectoryURL: "https://router.example.test",
		GadgetID:     "nixos-resolver",
		Trust: &TrustConfig{
			BootstrapPins: []string{pin},
			BundleURL:     "https://router.example.test/_trust/bundle",
		},
	}
	rendered, err := cfg.RedactedJSON()
	if err != nil {
		t.Fatalf("RedactedJSON: %v", err)
	}
	output := string(rendered)
	if !strings.Contains(output, `"trust"`) || !strings.Contains(output, pin) {
		t.Fatalf("redacted config does not include trust settings: %s", output)
	}
}
