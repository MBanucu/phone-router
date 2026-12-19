package tunnel

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"math/rand/v2"
	"os"
	"os/exec"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/MBanucu/phone-router/agent/backoff"
	"github.com/MBanucu/phone-router/agent/config"
)

const (
	defaultStartupTimeout   = 30 * time.Second
	defaultProbeTimeout     = 2 * time.Second
	defaultProbeAttempts    = 5
	defaultProbeRetryDelay  = 2 * time.Second
	processStopWait         = 2 * time.Second
	outputTailLines         = 10
	outputTailLineBytes     = 500
	outputScannerMaxBytes   = 1 << 20
	outputScannerBufferSize = 64 * 1024
)

// Endpoint is one spawned tunnel's parsed, validated public address.
type Endpoint struct {
	Service   string
	Provider  string
	Address   string
	ExpiresAt int64
}

// Options tune the tunnel process lifecycle. Zero values select defaults;
// tests override timings, clock, command and the local probe.
type Options struct {
	StartupTimeout    time.Duration
	ProbeTimeout      time.Duration
	ProbeAttempts     int
	ProbeRetryDelay   time.Duration
	RestartInitial    time.Duration
	RestartMax        time.Duration
	RestartMultiplier float64
	RestartJitter     float64
	Clock             func() time.Time
	Random            func() float64
	LocalProbe        func(context.Context, int) error
	Command           func(config.Service, string) ([]string, error)
	KnownHostsPath    string
}

// Callbacks observe one tunnel supervisor. All callbacks are optional.
type Callbacks struct {
	OnEndpoint func(context.Context, Endpoint)
	OnGone     func(service string)
	OnRetry    func(service string, attempt int, delay time.Duration, err error)
}

// Supervisor runs one service's tunnel process, parses its endpoint, probes
// the local upstream, emits the endpoint, and restarts on death with backoff.
type Supervisor struct {
	service       config.Service
	options       Options
	restartPolicy backoff.Policy
	argv          []string
	lifetime      time.Duration
	callbacks     Callbacks

	mu      sync.Mutex
	started bool
	stopped bool
	cancel  context.CancelFunc
	done    chan struct{}
	cmd     *exec.Cmd
	pgid    int
}

// NewSupervisor validates the service, builds the provider command and keeps
// the supervisor idle until Start.
func NewSupervisor(service config.Service, options Options, callbacks Callbacks) (*Supervisor, error) {
	if err := config.ValidateServiceName(service.Name); err != nil {
		return nil, err
	}
	if err := validateLocalPort(service.LocalPort); err != nil {
		return nil, err
	}
	spec, err := specFor(service.Provider, service.EffectiveProtocol())
	if err != nil {
		return nil, err
	}
	normalized, policy, err := normalizeOptions(options)
	if err != nil {
		return nil, err
	}
	argv, err := buildCommand(service, spec, normalized)
	if err != nil {
		return nil, err
	}
	return &Supervisor{
		service:       service,
		options:       normalized,
		restartPolicy: policy,
		argv:          argv,
		lifetime:      spec.lifetime,
		callbacks:     normalizeCallbacks(callbacks),
	}, nil
}

func normalizeOptions(options Options) (Options, backoff.Policy, error) {
	if options.StartupTimeout < 0 {
		return Options{}, backoff.Policy{}, fmt.Errorf("startup timeout must not be negative: %s", options.StartupTimeout)
	}
	if options.ProbeTimeout < 0 {
		return Options{}, backoff.Policy{}, fmt.Errorf("probe timeout must not be negative: %s", options.ProbeTimeout)
	}
	if options.ProbeAttempts < 0 {
		return Options{}, backoff.Policy{}, fmt.Errorf("probe attempts must not be negative: %d", options.ProbeAttempts)
	}
	if options.ProbeRetryDelay < 0 {
		return Options{}, backoff.Policy{}, fmt.Errorf("probe retry delay must not be negative: %s", options.ProbeRetryDelay)
	}
	if options.StartupTimeout == 0 {
		options.StartupTimeout = defaultStartupTimeout
	}
	if options.ProbeTimeout == 0 {
		options.ProbeTimeout = defaultProbeTimeout
	}
	if options.ProbeAttempts == 0 {
		options.ProbeAttempts = defaultProbeAttempts
	}
	if options.ProbeRetryDelay == 0 {
		options.ProbeRetryDelay = defaultProbeRetryDelay
	}
	policy := backoff.Default()
	if options.RestartInitial != 0 || options.RestartMax != 0 ||
		options.RestartMultiplier != 0 || options.RestartJitter != 0 {
		if options.RestartInitial != 0 {
			policy.Initial = options.RestartInitial
		}
		if options.RestartMax != 0 {
			policy.Max = options.RestartMax
		}
		if options.RestartMultiplier != 0 {
			policy.Multiplier = options.RestartMultiplier
		}
		policy.Jitter = options.RestartJitter
	}
	if err := policy.Validate(); err != nil {
		return Options{}, backoff.Policy{}, fmt.Errorf("invalid restart backoff: %w", err)
	}
	if options.Clock == nil {
		options.Clock = time.Now
	}
	if options.Random == nil {
		options.Random = rand.Float64
	}
	if strings.TrimSpace(options.KnownHostsPath) == "" {
		options.KnownHostsPath = defaultKnownHostsPath()
	}
	return options, policy, nil
}

func buildCommand(service config.Service, spec providerSpec, options Options) ([]string, error) {
	if options.Command != nil {
		argv, err := options.Command(service, options.KnownHostsPath)
		if err != nil {
			return nil, fmt.Errorf("build tunnel command for %s: %w", service.Name, err)
		}
		if err := validateArgv(argv); err != nil {
			return nil, fmt.Errorf("invalid tunnel command for %s: %w", service.Name, err)
		}
		return argv, nil
	}
	if spec.ssh {
		if err := ensureKnownHostsParent(options.KnownHostsPath); err != nil {
			return nil, err
		}
	}
	argv := spec.command(service.LocalPort, options.KnownHostsPath)
	return argv, nil
}

func validateArgv(argv []string) error {
	if len(argv) == 0 {
		return errors.New("command must not be empty")
	}
	for _, part := range argv {
		if strings.TrimSpace(part) == "" {
			return errors.New("command parts must not be blank")
		}
	}
	return nil
}

func normalizeCallbacks(callbacks Callbacks) Callbacks {
	if callbacks.OnEndpoint == nil {
		callbacks.OnEndpoint = func(context.Context, Endpoint) {}
	}
	if callbacks.OnGone == nil {
		callbacks.OnGone = func(string) {}
	}
	if callbacks.OnRetry == nil {
		callbacks.OnRetry = func(string, int, time.Duration, error) {}
	}
	return callbacks
}

// Start launches the supervision goroutine; repeated or post-stop calls do nothing.
func (s *Supervisor) Start(parent context.Context) {
	s.mu.Lock()
	if s.started || s.stopped {
		s.mu.Unlock()
		return
	}
	ctx, cancel := context.WithCancel(parent)
	s.cancel = cancel
	s.started = true
	s.done = make(chan struct{})
	done := s.done
	s.mu.Unlock()
	go func() {
		defer close(done)
		s.run(ctx)
	}()
}

// Stop cancels supervision, kills the current process tree and waits for the
// supervisor goroutine to exit. Safe at any time and idempotent.
func (s *Supervisor) Stop() {
	s.mu.Lock()
	s.stopped = true
	cancel := s.cancel
	done := s.done
	s.mu.Unlock()
	if cancel != nil {
		cancel()
	}
	s.killCurrentTree()
	if done != nil {
		<-done
	}
}

func (s *Supervisor) run(ctx context.Context) {
	failures := 0
	for {
		if ctx.Err() != nil {
			return
		}
		emitted, err := s.runProcess(ctx)
		if ctx.Err() != nil {
			return
		}
		if emitted {
			s.callbacks.OnGone(s.service.Name)
			failures = 0
		}
		failures++
		delay := s.restartPolicy.Delay(failures, s.options.Random())
		s.callbacks.OnRetry(s.service.Name, failures, delay, err)
		if backoff.Wait(ctx, delay) != nil {
			return
		}
	}
}

type tunnelProcess struct {
	supervisor *Supervisor
	cmd        *exec.Cmd
	pgid       int
	reader     *os.File
	waitCh     chan error
	readDone   chan struct{}
	endpoints  chan string
	tail       *outputTail
	exited     bool
	waitErr    error
}

func (s *Supervisor) runProcess(ctx context.Context) (bool, error) {
	process, err := s.startProcess()
	if err != nil {
		return false, err
	}
	defer process.finish()

	address, err := process.awaitEndpoint(ctx)
	if err != nil {
		return false, err
	}
	if err := verifyLocalUpstream(ctx, s.service, s.options); err != nil {
		return false, fmt.Errorf(
			"local upstream on port %d is unhealthy: %w", s.service.LocalPort, err)
	}
	if err := process.ensureStillRunning(ctx, "tunnel exited before endpoint registration"); err != nil {
		return false, err
	}
	s.callbacks.OnEndpoint(ctx, Endpoint{
		Service:   s.service.Name,
		Provider:  s.service.Provider,
		Address:   address,
		ExpiresAt: s.expiresAt(),
	})
	return true, process.awaitExit(ctx, "tunnel exited")
}

func (s *Supervisor) startProcess() (*tunnelProcess, error) {
	reader, writer, err := os.Pipe()
	if err != nil {
		return nil, fmt.Errorf("create tunnel output pipe: %w", err)
	}
	cmd := exec.Command(s.argv[0], s.argv[1:]...)
	cmd.Stdout = writer
	cmd.Stderr = writer
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	if err := cmd.Start(); err != nil {
		writer.Close()
		reader.Close()
		return nil, fmt.Errorf("start tunnel %s: %w", s.argv[0], err)
	}
	writer.Close()
	pgid := cmd.Process.Pid
	s.setProcess(cmd, pgid)
	process := &tunnelProcess{
		supervisor: s,
		cmd:        cmd,
		pgid:       pgid,
		reader:     reader,
		waitCh:     make(chan error, 1),
		readDone:   make(chan struct{}),
		endpoints:  make(chan string, 1),
		tail:       &outputTail{},
	}
	go func() {
		defer close(process.readDone)
		s.readLines(reader, process.endpoints, process.tail)
	}()
	go func() { process.waitCh <- cmd.Wait() }()
	return process, nil
}

func (p *tunnelProcess) awaitEndpoint(ctx context.Context) (string, error) {
	timer := time.NewTimer(p.supervisor.options.StartupTimeout)
	defer timer.Stop()
	for {
		select {
		case <-ctx.Done():
			return "", ctx.Err()
		case <-timer.C:
			return "", fmt.Errorf(
				"%s tunnel did not print an endpoint within %s%s",
				p.supervisor.service.Provider,
				p.supervisor.options.StartupTimeout,
				p.tail.suffix())
		case err := <-p.waitCh:
			p.recordExit(err)
			return "", p.supervisor.exitError(
				"tunnel exited before printing an endpoint", err, p.tail)
		case address := <-p.endpoints:
			if err := ValidateAddress(address, "endpoint"); err != nil {
				continue
			}
			return address, nil
		}
	}
}

func (p *tunnelProcess) ensureStillRunning(ctx context.Context, prefix string) error {
	select {
	case <-ctx.Done():
		return ctx.Err()
	case err := <-p.waitCh:
		p.recordExit(err)
		return p.supervisor.exitError(prefix, err, p.tail)
	default:
		return nil
	}
}

func (p *tunnelProcess) awaitExit(ctx context.Context, prefix string) error {
	select {
	case <-ctx.Done():
		return ctx.Err()
	case err := <-p.waitCh:
		p.recordExit(err)
		return p.supervisor.exitError(prefix, err, p.tail)
	}
}

func (p *tunnelProcess) recordExit(err error) {
	p.exited = true
	p.waitErr = err
}

func (p *tunnelProcess) finish() {
	p.supervisor.killTree(p.pgid, p.cmd)
	_ = p.reader.Close()
	if !p.exited {
		select {
		case p.waitErr = <-p.waitCh:
			p.exited = true
		case <-time.After(processStopWait):
		}
	}
	select {
	case <-p.readDone:
	case <-time.After(processStopWait):
	}
	p.supervisor.clearProcess(p.cmd)
}

func (s *Supervisor) readLines(reader io.Reader, endpoints chan<- string, tail *outputTail) {
	scanner := bufio.NewScanner(reader)
	scanner.Buffer(make([]byte, outputScannerBufferSize), outputScannerMaxBytes)
	sent := false
	for scanner.Scan() {
		line := strings.TrimRight(scanner.Text(), "\r")
		tail.add(line)
		if sent {
			continue
		}
		address, ok := ParseEndpoint(s.service.Provider, line)
		if !ok {
			continue
		}
		if err := ValidateAddress(address, "endpoint"); err != nil {
			continue
		}
		select {
		case endpoints <- address:
			sent = true
		default:
		}
	}
	_, _ = io.Copy(io.Discard, reader)
}

func (s *Supervisor) expiresAt() int64 {
	lifetime := s.lifetime
	if lifetime <= 0 {
		lifetime = defaultEndpointLifetime
	}
	return s.options.Clock().Add(lifetime).UnixMilli()
}

func (s *Supervisor) exitError(prefix string, waitErr error, tail *outputTail) error {
	reason := "exit status 0"
	if waitErr != nil {
		reason = waitErr.Error()
	}
	return fmt.Errorf("%s: %s%s", prefix, reason, tail.suffix())
}

func (s *Supervisor) setProcess(cmd *exec.Cmd, pgid int) {
	s.mu.Lock()
	s.cmd = cmd
	s.pgid = pgid
	s.mu.Unlock()
}

func (s *Supervisor) clearProcess(cmd *exec.Cmd) {
	s.mu.Lock()
	if s.cmd == cmd {
		s.cmd = nil
		s.pgid = 0
	}
	s.mu.Unlock()
}

func (s *Supervisor) killCurrentTree() {
	s.mu.Lock()
	cmd := s.cmd
	pgid := s.pgid
	s.mu.Unlock()
	s.killTree(pgid, cmd)
}

func (s *Supervisor) killTree(pgid int, cmd *exec.Cmd) {
	if pgid > 0 {
		_ = syscall.Kill(-pgid, syscall.SIGKILL)
	}
	if cmd != nil && cmd.Process != nil {
		_ = cmd.Process.Kill()
	}
}

type outputTail struct {
	mu    sync.Mutex
	lines []string
}

func (t *outputTail) add(line string) {
	if len(line) > outputTailLineBytes {
		line = line[len(line)-outputTailLineBytes:]
	}
	t.mu.Lock()
	defer t.mu.Unlock()
	if len(t.lines) == outputTailLines {
		t.lines = append(t.lines[1:], line)
		return
	}
	t.lines = append(t.lines, line)
}

func (t *outputTail) suffix() string {
	t.mu.Lock()
	defer t.mu.Unlock()
	if len(t.lines) == 0 {
		return ""
	}
	return ": last output: " + strings.Join(t.lines, " | ")
}
