package main

import (
	"flag"
	"fmt"
	"io"
	"strings"

	"github.com/MBanucu/phone-router/agent/sshhostkey"
)

func runSSHHostkey(args []string, stdout, stderr io.Writer) int {
	if len(args) == 0 {
		printSSHHostkeyUsage(stderr)
		return exitUsage
	}
	switch args[0] {
	case "pin":
		return runSSHHostkeyPin(args[1:], stdout, stderr)
	case "verify":
		return runSSHHostkeyVerify(args[1:], stdout, stderr)
	case "stage-rotation":
		return runSSHHostkeyStageRotation(args[1:], stdout, stderr)
	case "retire-old":
		return runSSHHostkeyRetireOld(args[1:], stdout, stderr)
	default:
		printSSHHostkeyUsage(stderr)
		return exitUsage
	}
}

func printSSHHostkeyUsage(stderr io.Writer) {
	fmt.Fprintln(stderr, "usage: phone-router-agent ssh-hostkey pin --known-hosts FILE --public-key FILE --fingerprint SHA256:...")
	fmt.Fprintln(stderr, "       phone-router-agent ssh-hostkey verify --known-hosts FILE [--server-key FILE]")
	fmt.Fprintln(stderr, "       phone-router-agent ssh-hostkey stage-rotation --known-hosts FILE --public-key FILE --fingerprint SHA256:...")
	fmt.Fprintln(stderr, "       phone-router-agent ssh-hostkey retire-old --known-hosts FILE --fingerprint SHA256:...")
}

func runSSHHostkeyPin(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent ssh-hostkey pin", flag.ContinueOnError)
	flags.SetOutput(stderr)
	knownHosts := flags.String("known-hosts", "", "path to the dedicated known_hosts pin file")
	publicKey := flags.String("public-key", "", "path to the trusted out-of-band public host key file")
	fingerprint := flags.String("fingerprint", "", "trusted-channel SHA256 host-key fingerprint")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent ssh-hostkey pin --known-hosts FILE --public-key FILE --fingerprint SHA256:...")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 ||
		strings.TrimSpace(*knownHosts) == "" ||
		strings.TrimSpace(*publicKey) == "" ||
		strings.TrimSpace(*fingerprint) == "" {
		flags.Usage()
		return exitUsage
	}
	keyBytes, err := sshhostkey.LoadPublicKeyFile(strings.TrimSpace(*publicKey))
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	pinned, err := sshhostkey.Pin(
		strings.TrimSpace(*knownHosts),
		keyBytes,
		strings.TrimSpace(*fingerprint))
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fmt.Fprintf(
		stdout,
		"pinned alias=%s fingerprint=%s\n",
		sshhostkey.Alias,
		pinned.Fingerprint)
	return exitOK
}

func runSSHHostkeyVerify(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent ssh-hostkey verify", flag.ContinueOnError)
	flags.SetOutput(stderr)
	knownHosts := flags.String("known-hosts", "", "path to the dedicated known_hosts pin file")
	serverKey := flags.String("server-key", "", "optional server public host key to match against the pin file")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent ssh-hostkey verify --known-hosts FILE [--server-key FILE]")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*knownHosts) == "" {
		flags.Usage()
		return exitUsage
	}
	pins, err := sshhostkey.Load(strings.TrimSpace(*knownHosts))
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fingerprints := make([]string, 0, len(pins))
	for _, pin := range pins {
		fingerprints = append(fingerprints, pin.Fingerprint)
	}
	output := fmt.Sprintf(
		"verified alias=%s pins=%d fingerprints=%s",
		sshhostkey.Alias,
		len(pins),
		strings.Join(fingerprints, ","))
	if strings.TrimSpace(*serverKey) != "" {
		keyBytes, err := sshhostkey.LoadPublicKeyFile(strings.TrimSpace(*serverKey))
		if err != nil {
			fmt.Fprintf(stderr, "error: %v\n", err)
			return exitError
		}
		matched, err := sshhostkey.Verify(strings.TrimSpace(*knownHosts), keyBytes)
		if err != nil {
			fmt.Fprintf(stderr, "error: %v\n", err)
			return exitError
		}
		output += " matched=" + matched.Fingerprint
	}
	fmt.Fprintln(stdout, output)
	return exitOK
}

func runSSHHostkeyStageRotation(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent ssh-hostkey stage-rotation", flag.ContinueOnError)
	flags.SetOutput(stderr)
	knownHosts := flags.String("known-hosts", "", "path to the dedicated known_hosts pin file")
	publicKey := flags.String("public-key", "", "path to the trusted out-of-band new public host key file")
	fingerprint := flags.String("fingerprint", "", "trusted-channel SHA256 fingerprint of the new host key")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent ssh-hostkey stage-rotation --known-hosts FILE --public-key FILE --fingerprint SHA256:...")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 ||
		strings.TrimSpace(*knownHosts) == "" ||
		strings.TrimSpace(*publicKey) == "" ||
		strings.TrimSpace(*fingerprint) == "" {
		flags.Usage()
		return exitUsage
	}
	keyBytes, err := sshhostkey.LoadPublicKeyFile(strings.TrimSpace(*publicKey))
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	active, err := sshhostkey.StageRotation(
		strings.TrimSpace(*knownHosts),
		keyBytes,
		strings.TrimSpace(*fingerprint))
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fingerprints := make([]string, 0, len(active))
	for _, key := range active {
		fingerprints = append(fingerprints, key.Fingerprint)
	}
	fmt.Fprintf(
		stdout,
		"staged alias=%s added=%s active=%s\n",
		sshhostkey.Alias,
		active[len(active)-1].Fingerprint,
		strings.Join(fingerprints, ","))
	return exitOK
}

func runSSHHostkeyRetireOld(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent ssh-hostkey retire-old", flag.ContinueOnError)
	flags.SetOutput(stderr)
	knownHosts := flags.String("known-hosts", "", "path to the dedicated known_hosts pin file")
	fingerprint := flags.String("fingerprint", "", "SHA256 fingerprint of the old host key to retire")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent ssh-hostkey retire-old --known-hosts FILE --fingerprint SHA256:...")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 ||
		strings.TrimSpace(*knownHosts) == "" ||
		strings.TrimSpace(*fingerprint) == "" {
		flags.Usage()
		return exitUsage
	}
	oldFingerprint := strings.TrimSpace(*fingerprint)
	remaining, err := sshhostkey.RetireOld(
		strings.TrimSpace(*knownHosts),
		oldFingerprint)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fmt.Fprintf(
		stdout,
		"retired alias=%s removed=%s remaining=%s\n",
		sshhostkey.Alias,
		oldFingerprint,
		remaining.Fingerprint)
	return exitOK
}
