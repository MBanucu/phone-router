package tunnel

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

const defaultEndpointLifetime = 24 * time.Hour

type providerSpec struct {
	lifetime time.Duration
	ssh      bool
	parse    func(string) (string, bool)
	command  func(localPort int, knownHostsPath string) []string
}

func specFor(provider, protocol string) (providerSpec, error) {
	if protocol == "" {
		protocol = config.ProtocolHTTP
	}
	if protocol != config.ProtocolHTTP && protocol != config.ProtocolTCP {
		return providerSpec{}, fmt.Errorf("protocol %q is not supported by the Go agent", protocol)
	}
	if protocol == config.ProtocolTCP && provider != "pinggy" {
		return providerSpec{}, fmt.Errorf("provider %q does not support tcp in the Go agent", provider)
	}
	switch provider {
	case "cloudflare-quick":
		return providerSpec{
			parse: func(line string) (string, bool) { return ParseEndpoint(provider, line) },
			command: func(localPort int, _ string) []string {
				return []string{
					"cloudflared", "tunnel", "--no-autoupdate", "--url",
					"http://127.0.0.1:" + strconv.Itoa(localPort),
				}
			},
		}, nil
	case "pinggy":
		destination := "free.pinggy.io"
		if protocol == config.ProtocolTCP {
			destination = "tcp@free.pinggy.io"
		}
		return sshSpec(provider, 60*time.Minute, func(localPort int) []string {
			return []string{
				"-p", "443", "-T", "-o", "BatchMode=yes",
				"-R0:localhost:" + strconv.Itoa(localPort), destination,
			}
		}), nil
	case "localhost-run":
		return sshSpec(provider, 0, func(localPort int) []string {
			return []string{
				"-T", "-o", "BatchMode=yes",
				"-R80:localhost:" + strconv.Itoa(localPort), "nokey@localhost.run",
			}
		}), nil
	case "serveo":
		return sshSpec(provider, 10*time.Minute, func(localPort int) []string {
			return []string{
				"-p", "443", "-T",
				"-R80:localhost:" + strconv.Itoa(localPort), "serveo.net",
			}
		}), nil
	case "tailscale-serve":
		return providerSpec{
			parse: func(line string) (string, bool) { return ParseEndpoint(provider, line) },
			command: func(localPort int, _ string) []string {
				port := strconv.Itoa(localPort)
				return []string{
					"tailscale", "serve", "--http=" + port,
					"http://127.0.0.1:" + port,
				}
			},
		}, nil
	case "zrok":
		return providerSpec{
			parse: func(line string) (string, bool) { return ParseEndpoint(provider, line) },
			command: func(localPort int, _ string) []string {
				return []string{
					"zrok2", "share", "public", "--headless",
					"http://127.0.0.1:" + strconv.Itoa(localPort),
				}
			},
		}, nil
	default:
		return providerSpec{}, fmt.Errorf("tunnel provider %q is not supported by the Go agent", provider)
	}
}

func sshSpec(provider string, lifetime time.Duration, args func(int) []string) providerSpec {
	return providerSpec{
		lifetime: lifetime,
		ssh:      true,
		parse:    func(line string) (string, bool) { return ParseEndpoint(provider, line) },
		command: func(localPort int, knownHostsPath string) []string {
			return append(sshOptions(knownHostsPath), args(localPort)...)
		},
	}
}

func sshOptions(knownHostsPath string) []string {
	return []string{
		"ssh",
		"-o", "ExitOnForwardFailure=yes",
		"-o", "StrictHostKeyChecking=accept-new",
		"-o", "UserKnownHostsFile=" + knownHostsPath,
		"-o", "GlobalKnownHostsFile=/dev/null",
		"-o", "ServerAliveInterval=30",
	}
}

// Command builds the provider's HTTP argv slice without a shell so configured
// ports and paths are passed as literal arguments. Mirrors the Java runners.
func Command(provider string, localPort int, knownHostsPath string) ([]string, error) {
	return CommandForProtocol(provider, config.ProtocolHTTP, localPort, knownHostsPath)
}

// CommandForProtocol builds the provider's argv slice for an HTTP or TCP transport.
func CommandForProtocol(
	provider, protocol string,
	localPort int,
	knownHostsPath string) ([]string, error) {
	if err := validateLocalPort(localPort); err != nil {
		return nil, err
	}
	spec, err := specFor(provider, protocol)
	if err != nil {
		return nil, err
	}
	if spec.ssh {
		if strings.TrimSpace(knownHostsPath) == "" {
			return nil, errors.New("knownHostsPath is required for ssh tunnel providers")
		}
	}
	return spec.command(localPort, knownHostsPath), nil
}

func validateLocalPort(localPort int) error {
	if localPort < 1 || localPort > 65535 {
		return fmt.Errorf("localPort must be between 1 and 65535: %d", localPort)
	}
	return nil
}

func defaultKnownHostsPath() string {
	home, err := os.UserHomeDir()
	if err != nil || strings.TrimSpace(home) == "" {
		home = "."
	}
	return filepath.Join(home, ".phone-router", "ssh", "known_hosts")
}

func ensureKnownHostsParent(path string) error {
	parent := filepath.Dir(path)
	if parent == "" || parent == "." {
		return nil
	}
	if err := os.MkdirAll(parent, 0o700); err != nil {
		return fmt.Errorf("create ssh known_hosts directory %s: %w", parent, err)
	}
	return nil
}
