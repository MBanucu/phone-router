package main

import (
	"flag"
	"fmt"
	"io"
	"os"
	"path/filepath"

	"github.com/MBanucu/phone-router/agent/config"
)

func main() {
	os.Exit(run(os.Args[1:], os.Getenv, os.Stdout, os.Stderr))
}

func run(args []string, getenv func(string) string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent", flag.ContinueOnError)
	flags.SetOutput(stderr)
	configPath := flags.String("config", defaultConfigPath(getenv), "path to the agent config JSON file")
	printConfig := flags.Bool("print-config", false, "print the redacted configuration and exit")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] --print-config")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return 2
	}
	if flags.NArg() != 0 {
		flags.Usage()
		return 2
	}
	if !*printConfig {
		flags.Usage()
		return 2
	}
	cfg, err := config.Load(*configPath, getenv)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return 1
	}
	rendered, err := cfg.RedactedJSON()
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return 1
	}
	if _, err := fmt.Fprintf(stdout, "%s\n", rendered); err != nil {
		fmt.Fprintf(stderr, "error: write config: %v\n", err)
		return 1
	}
	return 0
}

func defaultConfigPath(getenv func(string) string) string {
	base := getenv("XDG_CONFIG_HOME")
	if base == "" {
		home := getenv("HOME")
		if home == "" {
			return "phone-router-agent.json"
		}
		base = filepath.Join(home, ".config")
	}
	return filepath.Join(base, "phone-router", "agent.json")
}
