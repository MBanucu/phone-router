package main

import (
	"bytes"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/config"
)

const cliToken = "cli-secret-token"

func writeCLIFile(t *testing.T, dir, name, contents string) string {
	t.Helper()
	path := filepath.Join(dir, name)
	if err := os.WriteFile(path, []byte(contents), 0o600); err != nil {
		t.Fatalf("write %s: %v", name, err)
	}
	return path
}

func tokenEnv(name string) string {
	if name == config.TokenEnv {
		return cliToken
	}
	return ""
}

func TestRunPrintConfigRedactsToken(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "--print-config"}, tokenEnv, &stdout, &stderr)

	if code != 0 {
		t.Fatalf("run exit code = %d, want 0; stderr: %s", code, stderr.String())
	}
	if stderr.Len() != 0 {
		t.Errorf("stderr = %q, want empty", stderr.String())
	}
	output := stdout.String()
	if strings.Contains(output, cliToken) {
		t.Fatalf("printed config leaked the token:\n%s", output)
	}
	if !strings.Contains(output, `"token": "[REDACTED]"`) {
		t.Errorf("printed config does not show a redacted token:\n%s", output)
	}
	if !strings.Contains(output, `"gadgetId": "laptop-1"`) {
		t.Errorf("printed config is missing gadgetId:\n%s", output)
	}
	if !strings.Contains(output, `"name": "herdr"`) {
		t.Errorf("printed config is missing services:\n%s", output)
	}
}

func TestRunRejectsTokenArgumentWithoutEchoingValue(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{}`)
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "--print-config", "--token", cliToken}, tokenEnv, &stdout, &stderr)

	if code != 2 {
		t.Fatalf("run exit code = %d, want 2", code)
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if strings.Contains(stderr.String(), cliToken) {
		t.Fatalf("error output leaked the token argument:\n%s", stderr.String())
	}
	if !strings.Contains(stderr.String(), "flag provided but not defined") {
		t.Errorf("stderr = %q, want unknown flag error", stderr.String())
	}
}

func TestRunRequiresPrintConfigMode(t *testing.T) {
	var stdout, stderr bytes.Buffer

	code := run(nil, tokenEnv, &stdout, &stderr)

	if code != 2 {
		t.Fatalf("run exit code = %d, want 2", code)
	}
	if !strings.Contains(stderr.String(), "--print-config") {
		t.Errorf("usage does not mention --print-config:\n%s", stderr.String())
	}
}

func TestRunReportsInvalidTokenWithoutLeakingIt(t *testing.T) {
	dir := t.TempDir()
	configPath := writeCLIFile(t, dir, "agent.json", `{
  "directoryUrl": "https://router.example.test",
  "gadgetId": "laptop-1",
  "services": [{"name": "herdr", "localPort": 7681, "provider": "cloudflare-quick"}]
}`)
	secret := "invalid secret token"
	var stdout, stderr bytes.Buffer

	code := run([]string{"--config", configPath, "--print-config"}, func(string) string { return secret }, &stdout, &stderr)

	if code != 1 {
		t.Fatalf("run exit code = %d, want 1", code)
	}
	if stdout.Len() != 0 {
		t.Errorf("stdout = %q, want empty", stdout.String())
	}
	if strings.Contains(stderr.String(), secret) {
		t.Fatalf("error output leaked the token:\n%s", stderr.String())
	}
	if !strings.Contains(stderr.String(), "token") {
		t.Errorf("stderr = %q, want token validation error", stderr.String())
	}
}
