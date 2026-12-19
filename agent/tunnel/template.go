package tunnel

import (
	"errors"
	"fmt"
	"reflect"
	"strconv"
	"strings"

	"github.com/MBanucu/phone-router/agent/config"
)

// Template is a directory-armed provider argv template. The agent accepts only
// templates that match its allowlisted command for the provider and protocol.
type Template struct {
	Provider        string   `json:"provider"`
	Protocol        string   `json:"protocol"`
	LifetimeSeconds *int64   `json:"lifetimeSeconds,omitempty"`
	Argv            []string `json:"argv"`
}

// ValidateProvider checks that a provider name is supported by this agent.
func ValidateProvider(provider string) error {
	if strings.TrimSpace(provider) == "" {
		return errors.New("provider must not be blank")
	}
	_, err := specFor(provider, config.ProtocolHTTP)
	return err
}

// Validate fails closed unless the template exactly matches the local
// allowlisted argv for its provider and protocol.
func (t Template) Validate() error {
	if strings.TrimSpace(t.Provider) == "" {
		return errors.New("template provider must not be blank")
	}
	if strings.TrimSpace(t.Protocol) == "" {
		return errors.New("template protocol must not be blank")
	}
	spec, err := specFor(t.Provider, t.Protocol)
	if err != nil {
		return fmt.Errorf("template provider: %w", err)
	}
	if spec.lifetime > 0 {
		want := int64(spec.lifetime.Seconds())
		if t.LifetimeSeconds == nil || *t.LifetimeSeconds != want {
			return fmt.Errorf("template lifetime for %s must be %d seconds", t.Provider, want)
		}
	} else if t.LifetimeSeconds != nil {
		return fmt.Errorf("template provider %s has no fixed lifetime", t.Provider)
	}
	if len(t.Argv) == 0 || len(t.Argv) > 64 {
		return errors.New("template argv must contain 1..64 tokens")
	}
	for _, token := range t.Argv {
		if token == "" || strings.TrimSpace(token) == "" {
			return errors.New("template argv must not contain blank tokens")
		}
		if len(token) > 1024 {
			return errors.New("template argv token too long")
		}
		if strings.ContainsAny(token, "\x00\r\n\x7f") {
			return errors.New("template argv contains a control character")
		}
	}
	expected := spec.command(7681, "{knownHosts}")
	for index := range expected {
		expected[index] = strings.ReplaceAll(expected[index], "7681", "{port}")
	}
	if !reflect.DeepEqual(t.Argv, expected) {
		return fmt.Errorf("template argv does not match allowlisted %s command", t.Provider)
	}
	return nil
}

// Command renders the validated template for a local port and known-hosts path.
func (t Template) Command(localPort int, knownHostsPath string) ([]string, error) {
	if err := t.Validate(); err != nil {
		return nil, err
	}
	if localPort < 1 || localPort > 65535 {
		return nil, fmt.Errorf("localPort must be between 1 and 65535: %d", localPort)
	}
	if strings.TrimSpace(knownHostsPath) == "" {
		if !templateNeedsKnownHosts(t.Argv) {
			knownHostsPath = defaultKnownHostsPath()
		} else {
			return nil, errors.New("knownHostsPath must not be blank")
		}
	}
	if strings.ContainsAny(knownHostsPath, "\x00\r\n\x7f") {
		return nil, errors.New("knownHostsPath contains a control character")
	}
	port := strconv.Itoa(localPort)
	rendered := make([]string, len(t.Argv))
	for index, token := range t.Argv {
		value := strings.ReplaceAll(token, "{port}", port)
		value = strings.ReplaceAll(value, "{knownHosts}", knownHostsPath)
		rendered[index] = value
	}
	return rendered, nil
}

func templateNeedsKnownHosts(argv []string) bool {
	for _, token := range argv {
		if strings.Contains(token, "{knownHosts}") {
			return true
		}
	}
	return false
}
