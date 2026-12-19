package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"
	"time"

	"github.com/MBanucu/phone-router/agent/client"
	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/localca"
	"github.com/MBanucu/phone-router/agent/localproxy"
	"github.com/MBanucu/phone-router/agent/registrar"
	"github.com/MBanucu/phone-router/agent/resolve"
	"github.com/MBanucu/phone-router/agent/resolver"
	"github.com/MBanucu/phone-router/agent/sshproxy"
	"github.com/MBanucu/phone-router/agent/subscriber"
	"github.com/MBanucu/phone-router/agent/trustbundle"
)

const (
	exitOK          = 0
	exitError       = 1
	exitUsage       = 2
	exitNotFound    = 3
	exitUnreachable = 4
	exitAuth        = 5
)

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	os.Exit(runContextWithInput(ctx, os.Args[1:], os.Getenv, os.Stdin, os.Stdout, os.Stderr))
}

func run(args []string, getenv func(string) string, stdout, stderr io.Writer) int {
	return runContext(context.Background(), args, getenv, stdout, stderr)
}

func runContext(
	ctx context.Context,
	args []string,
	getenv func(string) string,
	stdout, stderr io.Writer) int {
	return runContextWithInput(ctx, args, getenv, strings.NewReader(""), stdout, stderr)
}

func runContextWithInput(
	ctx context.Context,
	args []string,
	getenv func(string) string,
	stdin io.Reader,
	stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent", flag.ContinueOnError)
	flags.SetOutput(stderr)
	configPath := flags.String("config", defaultConfigPath(getenv), "path to the agent config JSON file")
	printConfig := flags.Bool("print-config", false, "print the redacted configuration and exit")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] [--print-config]")
		fmt.Fprintln(stderr, "       phone-router-agent [--config FILE] resolve <service> [--json] [--probe]")
		fmt.Fprintln(stderr, "       phone-router-agent [--config FILE] ssh-proxy <service>")
		fmt.Fprintln(stderr, "       phone-router-agent ssh-hostkey pin --known-hosts FILE --public-key FILE --fingerprint SHA256:...")
		fmt.Fprintln(stderr, "       phone-router-agent ssh-hostkey verify --known-hosts FILE [--server-key FILE]")
		fmt.Fprintln(stderr, "       phone-router-agent ssh-hostkey stage-rotation --known-hosts FILE --public-key FILE --fingerprint SHA256:...")
		fmt.Fprintln(stderr, "       phone-router-agent ssh-hostkey retire-old --known-hosts FILE --fingerprint SHA256:...")
		fmt.Fprintln(stderr, "       phone-router-agent [--config FILE] local-proxy --listen 127.0.0.1:PORT [--suffix .dir] [--tls-cert-dir DIR]")
		fmt.Fprintln(stderr, "       phone-router-agent [--config FILE] daemon [--cache FILE]")
		fmt.Fprintln(stderr, "       phone-router-agent [--config FILE] resolver")
		fmt.Fprintln(stderr, "       phone-router-agent [--config FILE] trust install --state-dir DIR [--system-bundle FILE] [--base-bundle FILE]")
		fmt.Fprintln(stderr, "       phone-router-agent trust sign --ca-dir DIR --signer-key FILE --bundle-file FILE")
		fmt.Fprintln(stderr, "       phone-router-agent [--config FILE] trust verify --name demo.dir [--connect HOST:PORT] [--ca-file FILE] [--state-dir DIR]")
		fmt.Fprintln(stderr, "       phone-router-agent ca bundle --dir DIR")
		fmt.Fprintln(stderr, "       phone-router-agent ca issue --dir DIR --name demo.dir")
		fmt.Fprintln(stderr, "       phone-router-agent ca rotate --dir DIR")
		fmt.Fprintln(stderr, "       phone-router-agent ca revoke --dir DIR --id dir-local-ca-1")
		fmt.Fprintln(stderr, "resolve/ssh-proxy exit codes: 0 ok, 1 error, 2 usage, 3 not found, 4 unreachable, 5 auth failed")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if *printConfig {
		if flags.NArg() != 0 {
			flags.Usage()
			return exitUsage
		}
		cfg, err := loadConfig(*configPath, getenv, stderr)
		if err != nil {
			fmt.Fprintf(stderr, "error: %v\n", err)
			return exitError
		}
		return printRedactedConfig(cfg, stdout, stderr)
	}
	if flags.NArg() > 0 {
		switch flags.Arg(0) {
		case "resolve":
			return runResolve(flags.Args()[1:], *configPath, getenv, stdout, stderr)
		case "ssh-proxy":
			return runSSHProxy(ctx, flags.Args()[1:], *configPath, getenv, stdin, stdout, stderr)
		case "ssh-hostkey":
			return runSSHHostkey(flags.Args()[1:], stdout, stderr)
		case "local-proxy":
			return runLocalProxy(ctx, flags.Args()[1:], *configPath, getenv, stdout, stderr)
		case "daemon":
			return runDaemon(ctx, flags.Args()[1:], *configPath, getenv, stdout, stderr)
		case "resolver":
			return runResolver(ctx, flags.Args()[1:], *configPath, getenv, stdout, stderr)
		case "trust":
			return runTrust(ctx, flags.Args()[1:], *configPath, stdout, stderr)
		case "ca":
			return runCA(flags.Args()[1:], stdout, stderr)
		default:
			flags.Usage()
			return exitUsage
		}
	}
	cfg, err := loadConfig(*configPath, getenv, stderr)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	return runAgent(ctx, cfg, stdout, stderr)
}

func loadConfig(path string, getenv func(string) string, stderr io.Writer) (config.Config, error) {
	cfg, err := config.Load(path, getenv)
	if err != nil {
		return config.Config{}, err
	}
	for _, warning := range cfg.Warnings {
		fmt.Fprintf(stderr, "warning: %s\n", warning)
	}
	return cfg, nil
}

func printRedactedConfig(cfg config.Config, stdout, stderr io.Writer) int {
	rendered, err := cfg.RedactedJSON()
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	if _, err := fmt.Fprintf(stdout, "%s\n", rendered); err != nil {
		fmt.Fprintf(stderr, "error: write config: %v\n", err)
		return exitError
	}
	return exitOK
}

func runAgent(ctx context.Context, cfg config.Config, stdout, stderr io.Writer) int {
	agentCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	agent, err := client.New(cfg, client.Options{
		OnAdmitted: func(service string, lease client.Lease) {
			fmt.Fprintf(
				stdout,
				"admitted service=%s generation=%d rotateBy=%d\n",
				service,
				lease.Generation,
				lease.RotateBy)
		},
		OnRetry: func(attempt int, delay time.Duration, err error) {
			fmt.Fprintf(stderr, "reconnecting in %s (attempt %d): %v\n", delay, attempt, err)
		},
		OnRegistered: func(service, endpoint string) {
			fmt.Fprintf(stdout, "registered service=%s endpoint=%s\n", service, endpoint)
		},
		OnTunnelRetry: func(service string, attempt int, delay time.Duration, err error) {
			fmt.Fprintf(
				stderr,
				"restarting tunnel for %s in %s (attempt %d): %v\n",
				service,
				delay,
				attempt,
				err)
		},
		OnTunnelError: func(service string, err error) {
			fmt.Fprintf(stderr, "tunnel registration error for %s: %v\n", service, err)
		},
	})
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	registrarServer, err := startRegistrar(agentCtx, cfg, stdout, stderr)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	if registrarServer != nil {
		defer func() {
			if err := registrarServer.Close(); err != nil {
				fmt.Fprintf(stderr, "registrar shutdown error: %v\n", err)
			}
		}()
	}
	if err := publishConfiguredServices(agentCtx, cfg, stdout); err != nil {
		cancel()
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	if err := agent.Run(agentCtx); err != nil {
		cancel()
		if ctx.Err() != nil && errors.Is(err, context.Canceled) {
			return exitOK
		}
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	cancel()
	return exitOK
}

func publishConfiguredServices(ctx context.Context, cfg config.Config, stdout io.Writer) error {
	if cfg.Registrar == nil {
		for _, service := range cfg.Services {
			if service.Publish {
				return fmt.Errorf("publish %s: registrar config is required", service.Name)
			}
		}
		return nil
	}
	var client *registrar.Client
	for _, service := range cfg.Services {
		if !service.Publish {
			continue
		}
		if client == nil {
			created, err := registrar.NewClient(
				cfg.Registrar.APIListen, cfg.Registrar.Hostname, cfg.Registrar.APIKey)
			if err != nil {
				return err
			}
			client = created
		}
		origin := fmt.Sprintf("127.0.0.1:%d", service.LocalPort)
		declaration, err := client.Register(ctx, service.Name, origin)
		if err != nil {
			return fmt.Errorf("publish %s: %w", service.Name, err)
		}
		fmt.Fprintf(
			stdout,
			"published name=%s origin=%s generation=%d expiresAt=%d\n",
			declaration.Name,
			declaration.Origin,
			declaration.Generation,
			declaration.ExpiresAt)
	}
	return nil
}

func startRegistrar(
	ctx context.Context,
	cfg config.Config,
	stdout, stderr io.Writer) (*registrar.Server, error) {
	if cfg.Registrar == nil {
		return nil, nil
	}
	declarer, err := registrar.NewHTTPDeclarer(cfg.DirectoryURL, cfg.Token, nil)
	if err != nil {
		return nil, err
	}
	server, err := registrar.New(
		registrar.Config{
			Hostname:  cfg.Registrar.Hostname,
			DNSListen: cfg.Registrar.DNSListen,
			APIListen: cfg.Registrar.APIListen,
			APIKey:    cfg.Registrar.APIKey,
		},
		declarer,
		registrar.Options{
			OnError: func(err error) {
				fmt.Fprintf(stderr, "registrar error: %v\n", err)
			},
		})
	if err != nil {
		return nil, err
	}
	if err := server.Start(ctx); err != nil {
		_ = server.Close()
		return nil, err
	}
	fmt.Fprintf(
		stdout,
		"registrar listening dns=%s api=%s host=%s\n",
		cfg.Registrar.DNSListen,
		cfg.Registrar.APIListen,
		cfg.Registrar.Hostname)
	return server, nil
}

func runDaemon(
	ctx context.Context,
	args []string,
	configPath string,
	getenv func(string) string,
	stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent daemon", flag.ContinueOnError)
	flags.SetOutput(stderr)
	cachePath := flags.String("cache", defaultCachePath(getenv), "path to the services cache JSON file")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] daemon [--cache FILE]")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 {
		flags.Usage()
		return exitUsage
	}
	cfg, err := loadConfig(configPath, getenv, stderr)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	daemon, err := subscriber.New(cfg, subscriber.Options{
		CachePath: *cachePath,
		OnApplied: func(entry subscriber.Entry) {
			fmt.Fprintf(
				stdout,
				"applied service=%s generation=%d endpoint=%s\n",
				entry.Service,
				entry.Generation,
				entry.Endpoint)
		},
		OnRemoved: func(service string) {
			fmt.Fprintf(stdout, "removed service=%s\n", service)
		},
		OnAck: func(ack subscriber.Ack) {
			fmt.Fprintf(stdout, "ack service=%s handoverId=%s\n", ack.Service, ack.HandoverID)
		},
		OnWarning: func(message string) {
			fmt.Fprintf(stderr, "warning: %s\n", message)
		},
		OnRetry: func(attempt int, delay time.Duration, err error) {
			fmt.Fprintf(stderr, "reconnecting in %s (attempt %d): %v\n", delay, attempt, err)
		},
	})
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	if err := daemon.Run(ctx); err != nil {
		if ctx.Err() != nil && errors.Is(err, context.Canceled) {
			return exitOK
		}
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	return exitOK
}

func runResolver(
	ctx context.Context,
	args []string,
	configPath string,
	getenv func(string) string,
	stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent resolver", flag.ContinueOnError)
	flags.SetOutput(stderr)
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] resolver")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 {
		flags.Usage()
		return exitUsage
	}
	cfg, err := loadConfig(configPath, getenv, stderr)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	server, err := resolver.New(cfg, resolver.Options{
		OnListening: func(address string) {
			fmt.Fprintf(
				stdout,
				"resolver listening addr=%s suffix=%s upstream=%s answer=%s\n",
				address,
				cfg.Resolver.Suffix,
				cfg.Resolver.Upstream,
				cfg.Resolver.Answer)
		},
		OnWarning: func(message string) {
			fmt.Fprintf(stderr, "warning: %s\n", message)
		},
	})
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	if err := server.Run(ctx); err != nil {
		if ctx.Err() != nil && errors.Is(err, context.Canceled) {
			return exitOK
		}
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	return exitOK
}

func runTrust(ctx context.Context, args []string, configPath string, stdout, stderr io.Writer) int {
	if len(args) == 0 {
		printTrustUsage(stderr)
		return exitUsage
	}
	switch args[0] {
	case "install":
		return runTrustInstall(ctx, args[1:], configPath, stdout, stderr)
	case "sign":
		return runTrustSign(args[1:], stdout, stderr)
	case "verify":
		return runTrustVerify(ctx, args[1:], stdout, stderr)
	default:
		fmt.Fprintf(stderr, "unknown trust command %q\n", args[0])
		printTrustUsage(stderr)
		return exitUsage
	}
}

func runTrustInstall(ctx context.Context, args []string, configPath string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent trust install", flag.ContinueOnError)
	flags.SetOutput(stderr)
	stateDir := flags.String("state-dir", "", "directory for trust state, active CA PEM and combined system CA bundle")
	systemBundle := flags.String("system-bundle", "", "optional combined system CA bundle output file")
	baseBundle := flags.String("base-bundle", "", "optional base CA bundle prepended into the system bundle")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] trust install --state-dir DIR [--system-bundle FILE] [--base-bundle FILE]")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*stateDir) == "" {
		flags.Usage()
		return exitUsage
	}
	settings, err := config.LoadTrustSettings(configPath)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	installer := trustbundle.Installer{
		StateDir:         *stateDir,
		SystemBundleFile: *systemBundle,
		BaseBundleFile:   *baseBundle,
		Pins:             settings.BootstrapPins,
	}
	result, err := installer.Run(ctx, settings.BundleURL)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fmt.Fprintf(
		stdout,
		"trust bundle generation=%d cas=%d revoked=%d changed=%t active-ca=%s\n",
		result.Generation,
		result.ActiveCAs,
		result.RevokedCAs,
		result.Changed,
		result.ActiveCAFile)
	return exitOK
}

func runTrustSign(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent trust sign", flag.ContinueOnError)
	flags.SetOutput(stderr)
	caDir := flags.String("ca-dir", "", "directory holding the local CA state and keys")
	signerKey := flags.String("signer-key", "", "ES256 signing key file created with mode 0600 when missing")
	bundleFile := flags.String("bundle-file", "", "trust bundle envelope output file")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent trust sign --ca-dir DIR --signer-key FILE --bundle-file FILE")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*caDir) == "" ||
		strings.TrimSpace(*signerKey) == "" || strings.TrimSpace(*bundleFile) == "" {
		flags.Usage()
		return exitUsage
	}
	authority, err := localca.LoadOrCreate(*caDir)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	active := authority.ActiveCAs()
	cas := make([]trustbundle.CA, 0, len(active))
	for _, ca := range active {
		cas = append(cas, trustbundle.CA{ID: ca.ID, Fingerprint: ca.Fingerprint, PEM: ca.PEM})
	}
	publisher := trustbundle.Publisher{
		SigningKeyFile: *signerKey,
		BundleFile:     *bundleFile,
	}
	result, err := publisher.Publish(cas, authority.RevokedFingerprints())
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fmt.Fprintf(
		stdout,
		"trust signed generation=%d pin=%s cas=%d revoked=%d bundle=%s\n",
		result.Generation,
		result.SignerKeyID,
		result.ActiveCAs,
		result.RevokedCAs,
		result.BundleFile)
	return exitOK
}

func runTrustVerify(ctx context.Context, args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent trust verify", flag.ContinueOnError)
	flags.SetOutput(stderr)
	name := flags.String("name", "", "directory name to verify (for example demo.dir)")
	connect := flags.String("connect", "", "optional host:port to connect to; defaults to <name>:443")
	caFile := flags.String("ca-file", "/etc/ssl/certs/ca-certificates.crt", "CA bundle used by the browser/system trust store")
	stateDir := flags.String("state-dir", "", "optional verified trust state directory for active CA and revocation checks")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent trust verify --name demo.dir [--connect HOST:PORT] [--ca-file FILE] [--state-dir DIR]")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*name) == "" {
		flags.Usage()
		return exitUsage
	}
	address := strings.TrimSpace(*connect)
	if address == "" {
		host := strings.TrimSuffix(strings.ToLower(strings.TrimSpace(*name)), ".")
		address = net.JoinHostPort(host, "443")
	}
	result, err := trustbundle.VerifyBrowserTrust(ctx, trustbundle.BrowserVerifyOptions{
		Name:     *name,
		Address:  address,
		CAFile:   *caFile,
		StateDir: *stateDir,
	})
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fmt.Fprintf(
		stdout,
		"browser trust verified name=%s address=%s issuer=%s leaf=%s expires=%s state=%t\n",
		result.Name,
		result.Address,
		result.IssuerFingerprint,
		result.LeafFingerprint,
		result.LeafExpiresAt.Format(time.RFC3339),
		result.StateChecked)
	return exitOK
}



func printTrustUsage(stderr io.Writer) {
	fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] trust install --state-dir DIR [--system-bundle FILE] [--base-bundle FILE]")
	fmt.Fprintln(stderr, "       phone-router-agent trust sign --ca-dir DIR --signer-key FILE --bundle-file FILE")
	fmt.Fprintln(stderr, "       phone-router-agent trust verify --name demo.dir [--connect HOST:PORT] [--ca-file FILE] [--state-dir DIR]")
}

func runCA(args []string, stdout, stderr io.Writer) int {
	if len(args) == 0 {
		printCAUsage(stderr)
		return exitUsage
	}
	switch args[0] {
	case "bundle":
		return runCABundle(args[1:], stdout, stderr)
	case "issue":
		return runCAIssue(args[1:], stdout, stderr)
	case "rotate":
		return runCARotate(args[1:], stdout, stderr)
	case "revoke":
		return runCARevoke(args[1:], stdout, stderr)
	default:
		fmt.Fprintf(stderr, "unknown ca command %q\n", args[0])
		printCAUsage(stderr)
		return exitUsage
	}
}

func printCAUsage(stderr io.Writer) {
	fmt.Fprintln(stderr, "usage: phone-router-agent ca bundle --dir DIR")
	fmt.Fprintln(stderr, "       phone-router-agent ca issue --dir DIR --name demo.dir")
	fmt.Fprintln(stderr, "       phone-router-agent ca rotate --dir DIR")
	fmt.Fprintln(stderr, "       phone-router-agent ca revoke --dir DIR --id dir-local-ca-1")
}

func runCARotate(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent ca rotate", flag.ContinueOnError)
	flags.SetOutput(stderr)
	dir := flags.String("dir", "", "directory holding the local CA state and keys")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent ca rotate --dir DIR")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*dir) == "" {
		flags.Usage()
		return exitUsage
	}
	authority, err := localca.LoadOrCreate(*dir)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	rotated, err := authority.Rotate()
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fmt.Fprintf(stdout, "rotated id=%s fingerprint=%s\n", rotated.ID, rotated.Fingerprint)
	return exitOK
}

func runCARevoke(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent ca revoke", flag.ContinueOnError)
	flags.SetOutput(stderr)
	dir := flags.String("dir", "", "directory holding the local CA state and keys")
	id := flags.String("id", "", "active CA id to revoke and destroy")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent ca revoke --dir DIR --id dir-local-ca-1")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*dir) == "" || strings.TrimSpace(*id) == "" {
		flags.Usage()
		return exitUsage
	}
	authority, err := localca.LoadOrCreate(*dir)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	revoked, err := authority.Revoke(*id)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fmt.Fprintf(stdout, "revoked id=%s fingerprint=%s\n", revoked.ID, revoked.Fingerprint)
	return exitOK
}

func runCABundle(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent ca bundle", flag.ContinueOnError)
	flags.SetOutput(stderr)
	dir := flags.String("dir", "", "directory holding the local CA certificate and private key")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent ca bundle --dir DIR")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*dir) == "" {
		flags.Usage()
		return exitUsage
	}
	authority, err := localca.LoadOrCreate(*dir)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	if _, err := stdout.Write(authority.TrustBundlePEM()); err != nil {
		fmt.Fprintf(stderr, "error: write trust bundle: %v\n", err)
		return exitError
	}
	return exitOK
}

func runCAIssue(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent ca issue", flag.ContinueOnError)
	flags.SetOutput(stderr)
	dir := flags.String("dir", "", "directory holding the local CA certificate and private key")
	name := flags.String("name", "", "directory name to certify (for example demo.dir)")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent ca issue --dir DIR --name demo.dir")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*dir) == "" || strings.TrimSpace(*name) == "" {
		flags.Usage()
		return exitUsage
	}
	normalized, err := localca.ValidateDirectoryName(*name)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitUsage
	}
	authority, err := localca.LoadOrCreate(*dir)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	issued, err := authority.Issue(normalized)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	fmt.Fprintf(
		stdout,
		"issued name=%s cert=%s key=%s\n",
		issued.Name,
		issued.CertPath,
		issued.KeyPath)
	return exitOK
}

func defaultCachePath(getenv func(string) string) string {
	base := getenv("XDG_CACHE_HOME")
	if base == "" {
		home := getenv("HOME")
		if home == "" {
			return "phone-router-cache.json"
		}
		base = filepath.Join(home, ".cache")
	}
	return filepath.Join(base, "phone-router", "services.json")
}

type resolveOptions struct {
	service    string
	jsonOutput bool
	probe      bool
}

func runResolve(args []string, configPath string, getenv func(string) string, stdout, stderr io.Writer) int {
	options, ok := parseResolveArgs(args, stderr)
	if !ok {
		return exitUsage
	}
	if err := config.ValidateServiceName(options.service); err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitUsage
	}
	cfg, err := loadConfig(configPath, getenv, stderr)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	client, err := resolve.NewClient(cfg.DirectoryURL, string(cfg.Token), resolve.DefaultTimeout)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	lookup, err := client.Lookup(options.service)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return resolveExitCode(err)
	}
	if options.probe {
		return writeProbedResolve(lookup, options.jsonOutput, stdout, stderr)
	}
	if options.jsonOutput {
		return writeResolveJSON(lookup, stdout, stderr)
	}
	return writeResolveText(lookup, stdout, stderr)
}

func runSSHProxy(
	ctx context.Context,
	args []string,
	configPath string,
	getenv func(string) string,
	stdin io.Reader,
	stdout, stderr io.Writer) int {
	service, ok := parseSSHProxyArgs(args, stderr)
	if !ok {
		return exitUsage
	}
	if err := config.ValidateServiceName(service); err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitUsage
	}
	cfg, err := loadConfig(configPath, getenv, stderr)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	client, err := resolve.NewClient(cfg.DirectoryURL, string(cfg.Token), resolve.DefaultTimeout)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	resolver, err := sshproxy.NewResolver(client)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	chosen, err := resolver.Resolve(ctx, service)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return resolveExitCode(err)
	}
	fmt.Fprintf(stderr, "ssh-proxy: service=%s chosen %s %s\n", service, chosen.Kind, chosen.Address)
	connection, err := sshproxy.Dial(ctx, chosen, sshproxy.DefaultDialTimeout)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitUnreachable
	}
	defer connection.Close()
	if err := sshproxy.Pipe(ctx, connection, stdin, stdout); err != nil {
		if ctx.Err() != nil {
			return exitOK
		}
		fmt.Fprintf(stderr, "error: proxy stream: %v\n", err)
		return exitError
	}
	return exitOK
}

func parseSSHProxyArgs(args []string, stderr io.Writer) (string, bool) {
	if len(args) != 1 || strings.HasPrefix(args[0], "-") {
		fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] ssh-proxy <service>")
		return "", false
	}
	return args[0], true
}

func runLocalProxy(
	ctx context.Context,
	args []string,
	configPath string,
	getenv func(string) string,
	stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("phone-router-agent local-proxy", flag.ContinueOnError)
	flags.SetOutput(stderr)
	listen := flags.String("listen", "", "loopback address to listen on (host:port)")
	suffix := flags.String("suffix", "", "directory name suffix mapped to a service (for example .dir; defaults to resolver.suffix)")
	tlsCertDir := flags.String("tls-cert-dir", "", "local CA directory with ca-cert.pem and <name>.cert.pem/<name>.key.pem leaf files to terminate client TLS")
	flags.Usage = func() {
		fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] local-proxy --listen 127.0.0.1:PORT [--suffix .dir] [--tls-cert-dir DIR]")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		return exitUsage
	}
	if flags.NArg() != 0 || strings.TrimSpace(*listen) == "" {
		flags.Usage()
		return exitUsage
	}
	cfg, err := loadConfig(configPath, getenv, stderr)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	resolver, err := resolve.NewClient(cfg.DirectoryURL, string(cfg.Token), resolve.DefaultTimeout)
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	server, err := localproxy.NewServer(localProxyConfig(cfg, *listen, *suffix, *tlsCertDir, resolver,
		func(address net.Addr) {
			fmt.Fprintf(stdout, "local-proxy: listening on %s\n", address.String())
		},
		func(err error) {
			fmt.Fprintf(stderr, "local-proxy: %v\n", err)
		}))
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	if err := server.ListenAndServe(ctx); err != nil {
		if ctx.Err() != nil && errors.Is(err, context.Canceled) {
			return exitOK
		}
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	return exitOK
}

func localProxyConfig(
	cfg config.Config,
	listen, suffix, tlsCertDir string,
	resolver localproxy.ServiceResolver,
	onListen func(net.Addr),
	onError func(error)) localproxy.Config {
	if suffix == "" && cfg.Resolver != nil && cfg.Resolver.Suffix != "" {
		suffix = "." + cfg.Resolver.Suffix
	}
	services := make(map[string]bool, len(cfg.Services))
	endpointHostServices := make(map[string]bool)
	for _, service := range cfg.Services {
		services[service.Name] = true
		if service.UpstreamHostMode == config.UpstreamHostModeEndpoint {
			endpointHostServices[service.Name] = true
		}
	}
	return localproxy.Config{
		ListenAddr:           listen,
		Suffix:               suffix,
		Services:             services,
		Resolver:             resolver,
		EgressProxy:          cfg.EgressProxy,
		NoProxy:              cfg.NoProxy,
		EndpointHostServices: endpointHostServices,
		TLSCertDir:           tlsCertDir,
		OnListen:             onListen,
		OnError:              onError,
	}
}

func writeProbedResolve(lookup resolve.Lookup, jsonOutput bool, stdout, stderr io.Writer) int {
	report := resolve.NewProber().Probe(lookup)
	var code int
	if jsonOutput {
		rendered, err := lookup.FormatProbeJSON(report)
		if err != nil {
			fmt.Fprintf(stderr, "error: %v\n", err)
			return exitError
		}
		code = writeResolveOutput(rendered, stdout, stderr)
	} else {
		code = writeResolveOutput([]byte(lookup.FormatProbeText(report, time.Now())), stdout, stderr)
	}
	if code != exitOK {
		return code
	}
	if report.Chosen == nil {
		fmt.Fprintln(stderr, "error: no candidate reachable")
		return exitUnreachable
	}
	return exitOK
}

func parseResolveArgs(args []string, stderr io.Writer) (resolveOptions, bool) {
	if len(args) == 0 || strings.HasPrefix(args[0], "-") {
		printResolveUsage(stderr)
		return resolveOptions{}, false
	}
	options := resolveOptions{service: args[0]}
	for _, option := range args[1:] {
		switch option {
		case "--json":
			options.jsonOutput = true
		case "--probe":
			options.probe = true
		default:
			printResolveUsage(stderr)
			return resolveOptions{}, false
		}
	}
	return options, true
}

func printResolveUsage(stderr io.Writer) {
	fmt.Fprintln(stderr, "usage: phone-router-agent [--config FILE] resolve <service> [--json] [--probe]")
}

func resolveExitCode(err error) int {
	switch {
	case errors.Is(err, resolve.ErrNotFound):
		return exitNotFound
	case errors.Is(err, resolve.ErrAuth):
		return exitAuth
	case errors.Is(err, resolve.ErrUnreachable):
		return exitUnreachable
	default:
		return exitError
	}
}

func writeResolveText(lookup resolve.Lookup, stdout, stderr io.Writer) int {
	return writeResolveOutput([]byte(lookup.FormatText(time.Now())), stdout, stderr)
}

func writeResolveJSON(lookup resolve.Lookup, stdout, stderr io.Writer) int {
	rendered, err := lookup.FormatJSON()
	if err != nil {
		fmt.Fprintf(stderr, "error: %v\n", err)
		return exitError
	}
	return writeResolveOutput(rendered, stdout, stderr)
}

func writeResolveOutput(rendered []byte, stdout, stderr io.Writer) int {
	if _, err := stdout.Write(rendered); err != nil {
		fmt.Fprintf(stderr, "error: write resolve output: %v\n", err)
		return exitError
	}
	return exitOK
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
