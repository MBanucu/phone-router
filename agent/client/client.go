package client

import (
	"context"
	"errors"
	"fmt"
	"math/rand/v2"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/tunnel"
	"github.com/coder/websocket"
)

const (
	agentPath                 = "/_agent"
	maxMessageBytes           = 1 << 20
	defaultDialTimeout        = 10 * time.Second
	defaultPingInterval       = 30 * time.Second
	defaultPingTimeout        = 10 * time.Second
	defaultLeaseWindow        = 15 * time.Minute
	maxLeaseWindow            = 24 * time.Hour
	defaultRotationTimeout    = 60 * time.Second
	handshakeCloseReadTimeout = 2 * time.Second
	registerWriteTimeout      = 5 * time.Second
)

// Options tune the agent connection lifecycle. Zero values select defaults;
// a negative PingInterval disables client pings.
type Options struct {
	Backoff         Backoff
	DialTimeout     time.Duration
	PingInterval    time.Duration
	PingTimeout     time.Duration
	LeaseInterval   time.Duration
	RotationTimeout time.Duration
	Clock           func() time.Time
	OnAdmitted      func(service string, lease Lease)
	OnRetry         func(attempt int, delay time.Duration, err error)
	OnRegistered    func(service, endpoint string)
	OnTunnelRetry   func(service string, attempt int, delay time.Duration, err error)
	OnTunnelError   func(service string, err error)
	HTTPClient      *http.Client
	Random          func() float64
	Tunnel          tunnel.Options
}

type tunnelAttempt struct {
	token       uint64
	service     config.Service
	supervisor  *tunnel.Supervisor
	pending     bool
	endpoint    tunnel.Endpoint
	hasEndpoint bool
	ready       chan error
	readyOnce   sync.Once
}

func (a *tunnelAttempt) signalReady(err error) {
	a.readyOnce.Do(func() {
		a.ready <- err
	})
}

type leaseTiming struct {
	window      time.Duration
	rotateAfter time.Duration
}

type registeredEndpoint struct {
	endpoint tunnel.Endpoint
	token    uint64
}

type rotationDeadline struct {
	timing  leaseTiming
	due     time.Time
	version uint64
	active  bool
}

var (
	errNoActiveSession = errors.New("no active agent session")
	errStaleEndpoint   = errors.New("stale endpoint registration")
)

// Client holds one gadget's authenticated WSS control connection.
type Client struct {
	services        []config.Service
	token           config.Token
	endpoint        string
	backoff         Backoff
	dialTimeout     time.Duration
	pingInterval    time.Duration
	pingTimeout     time.Duration
	leaseInterval   time.Duration
	rotationTimeout time.Duration
	clock           func() time.Time
	onAdmitted      func(string, Lease)
	onRetry         func(int, time.Duration, error)
	onRegistered    func(service, endpoint string)
	onTunnelRetry   func(service string, attempt int, delay time.Duration, err error)
	onTunnelError   func(service string, err error)
	httpClient      *http.Client
	random          func() float64
	tunnelOptions   tunnel.Options

	mu             sync.Mutex
	session        *connectionSession
	lifecycleCtx   context.Context
	endpoints      map[string]tunnel.Endpoint
	endpointTokens map[string]uint64
	disabled       map[string]bool
	attempts       map[uint64]*tunnelAttempt
	current        map[string]*tunnelAttempt
	armedTemplates map[string][]tunnel.Template
	armedProviders map[string][]string
	appliedArms    map[string]string
	serviceConfigs map[string]config.Service
	rotateLocks    map[string]*sync.Mutex
	deadlines      map[string]*rotationDeadline
	deadlineWakes  map[string]chan struct{}
	nextToken      uint64
}

type connectionSession struct {
	conn       *websocket.Conn
	leases     map[string]Lease
	timings    map[string]leaseTiming
	writeMu    sync.Mutex
	regMu      sync.Mutex
	registered map[string]registeredEndpoint
}

// New validates the configuration and prepares the WSS client. No connection is made until Run.
func New(cfg config.Config, opts Options) (*Client, error) {
	if err := cfg.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent config: %w", err)
	}
	if err := cfg.Token.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent token: %w", err)
	}
	if len(cfg.Services) == 0 {
		return nil, errors.New("invalid agent config: services are required for live mode")
	}
	endpoint, err := agentEndpointURL(cfg.DirectoryURL)
	if err != nil {
		return nil, err
	}
	backoff := opts.Backoff
	if backoff == (Backoff{}) {
		backoff = DefaultBackoff()
	}
	if err := backoff.Validate(); err != nil {
		return nil, fmt.Errorf("invalid backoff: %w", err)
	}
	dialTimeout := opts.DialTimeout
	if dialTimeout == 0 {
		dialTimeout = defaultDialTimeout
	} else if dialTimeout < 0 {
		return nil, errors.New("dial timeout must not be negative")
	}
	pingInterval := opts.PingInterval
	if pingInterval == 0 {
		pingInterval = defaultPingInterval
	}
	pingTimeout := opts.PingTimeout
	if pingTimeout == 0 {
		pingTimeout = defaultPingTimeout
	} else if pingTimeout < 0 {
		return nil, errors.New("ping timeout must not be negative")
	}
	if opts.LeaseInterval < 0 {
		return nil, errors.New("lease interval must not be negative")
	}
	rotationTimeout := opts.RotationTimeout
	if rotationTimeout == 0 {
		rotationTimeout = defaultRotationTimeout
	} else if rotationTimeout < 0 {
		return nil, errors.New("rotation timeout must not be negative")
	}
	clock := opts.Clock
	if clock == nil {
		clock = time.Now
	}
	random := opts.Random
	if random == nil {
		random = rand.Float64
	}
	client := &Client{
		services:        append([]config.Service(nil), cfg.Services...),
		token:           cfg.Token,
		endpoint:        endpoint,
		backoff:         backoff,
		dialTimeout:     dialTimeout,
		pingInterval:    pingInterval,
		pingTimeout:     pingTimeout,
		leaseInterval:   opts.LeaseInterval,
		rotationTimeout: rotationTimeout,
		clock:           clock,
		onAdmitted:      opts.OnAdmitted,
		onRetry:         opts.OnRetry,
		onRegistered:    opts.OnRegistered,
		onTunnelRetry:   opts.OnTunnelRetry,
		onTunnelError:   opts.OnTunnelError,
		httpClient:      opts.HTTPClient,
		random:          random,
		tunnelOptions:   opts.Tunnel,
		endpoints:       make(map[string]tunnel.Endpoint),
		endpointTokens:  make(map[string]uint64),
		disabled:        make(map[string]bool),
		attempts:        make(map[uint64]*tunnelAttempt),
		current:         make(map[string]*tunnelAttempt),
		armedTemplates:  make(map[string][]tunnel.Template),
		armedProviders:  make(map[string][]string),
		appliedArms:     make(map[string]string),
		serviceConfigs:  make(map[string]config.Service, len(cfg.Services)),
		rotateLocks:     make(map[string]*sync.Mutex, len(cfg.Services)),
		deadlines:       make(map[string]*rotationDeadline, len(cfg.Services)),
		deadlineWakes:   make(map[string]chan struct{}, len(cfg.Services)),
	}
	for _, service := range client.services {
		client.serviceConfigs[service.Name] = service
		client.rotateLocks[service.Name] = &sync.Mutex{}
		client.deadlines[service.Name] = &rotationDeadline{}
		client.deadlineWakes[service.Name] = make(chan struct{}, 1)
	}
	for _, service := range client.services {
		if _, err := client.newAttempt(service, false); err != nil {
			return nil, err
		}
	}
	return client, nil
}

func (c *Client) templateFor(serviceName, provider string) (tunnel.Template, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, template := range c.armedTemplates[serviceName] {
		if template.Provider == provider {
			return template, true
		}
	}
	return tunnel.Template{}, false
}

func armsSignature(lease Lease) string {
	var builder strings.Builder
	for _, provider := range lease.Providers {
		builder.WriteString("p:")
		builder.WriteString(provider)
		builder.WriteString(";")
	}
	for _, template := range lease.Templates {
		builder.WriteString("t:")
		builder.WriteString(template.Provider)
		builder.WriteString("|")
		builder.WriteString(template.Protocol)
		builder.WriteString("|")
		if template.LifetimeSeconds != nil {
			builder.WriteString(strconv.FormatInt(*template.LifetimeSeconds, 10))
		}
		builder.WriteString("|")
		for _, arg := range template.Argv {
			builder.WriteString(arg)
			builder.WriteString("\x1f")
		}
		builder.WriteString(";")
	}
	return builder.String()
}

func (c *Client) applyArmedLease(base config.Service, lease Lease) error {
	if len(lease.Providers) == 0 && len(lease.Templates) == 0 {
		return nil
	}
	provider := base.Provider
	if len(lease.Providers) > 0 {
		provider = lease.Providers[0]
	}
	for _, template := range lease.Templates {
		if template.Protocol != base.EffectiveProtocol() {
			return fmt.Errorf("armed template protocol %q for %s does not match configured protocol %q",
				template.Protocol, base.Name, base.EffectiveProtocol())
		}
	}
	signature := armsSignature(lease)
	c.mu.Lock()
	if c.appliedArms[base.Name] == signature {
		c.mu.Unlock()
		return nil
	}
	c.appliedArms[base.Name] = signature
	c.armedProviders[base.Name] = append([]string(nil), lease.Providers...)
	c.armedTemplates[base.Name] = append([]tunnel.Template(nil), lease.Templates...)
	current := c.current[base.Name]
	c.mu.Unlock()
	if current != nil && len(lease.Templates) == 0 && current.service.Provider == provider {
		return nil
	}
	if current != nil {
		c.retireAttempt(current)
	}
	armed := base
	armed.Provider = provider
	_, err := c.newAttempt(armed, false)
	return err
}

func (c *Client) newAttempt(service config.Service, pending bool) (*tunnelAttempt, error) {
	c.mu.Lock()
	c.nextToken++
	token := c.nextToken
	c.mu.Unlock()
	callbacks := tunnel.Callbacks{
		OnEndpoint: func(ctx context.Context, endpoint tunnel.Endpoint) {
			c.onAttemptEndpoint(token, ctx, endpoint)
		},
		OnGone: func(serviceName string) {
			c.onAttemptGone(token, serviceName)
		},
		OnRetry: func(serviceName string, failures int, delay time.Duration, err error) {
			c.onAttemptRetry(token, serviceName, failures, delay, err)
		},
	}
	options := c.tunnelOptions
	if template, ok := c.templateFor(service.Name, service.Provider); ok {
		armed := template
		options.Command = func(svc config.Service, knownHostsPath string) ([]string, error) {
			return armed.Command(svc.LocalPort, knownHostsPath)
		}
	}
	supervisor, err := tunnel.NewSupervisor(service, options, callbacks)
	if err != nil {
		return nil, fmt.Errorf("service %s: %w", service.Name, err)
	}
	attempt := &tunnelAttempt{
		token:      token,
		service:    service,
		supervisor: supervisor,
		pending:    pending,
		ready:      make(chan error, 1),
	}
	c.mu.Lock()
	c.attempts[token] = attempt
	if !pending {
		if _, exists := c.current[service.Name]; !exists {
			c.current[service.Name] = attempt
		}
	}
	c.mu.Unlock()
	return attempt, nil
}

// Run connects, declares every configured manifest, serves the connection, and
// reconnects with backoff after transport drops. Terminal refusals and protocol
// failures stop Run instead of retrying.
func (c *Client) Run(ctx context.Context) error {
	if ctx == nil {
		return errors.New("context must not be nil")
	}
	runCtx, cancel := context.WithCancel(ctx)
	c.mu.Lock()
	c.lifecycleCtx = runCtx
	c.mu.Unlock()
	var rotationLoops sync.WaitGroup
	for _, service := range c.services {
		name := service.Name
		rotationLoops.Add(1)
		go func() {
			defer rotationLoops.Done()
			c.rotationLoop(runCtx, name)
		}()
	}
	defer func() {
		cancel()
		rotationLoops.Wait()
		c.stopAllTunnels()
	}()
	attempt := 0
	for {
		established, err := c.runOnce(runCtx)
		if err == nil {
			return nil
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if isTerminal(err) {
			return err
		}
		if established {
			attempt = 0
		}
		attempt++
		delay := c.backoff.Delay(attempt, c.random())
		if c.onRetry != nil {
			c.onRetry(attempt, delay, err)
		}
		if err := waitForRetry(runCtx, delay); err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			return err
		}
	}
}

func (c *Client) runOnce(ctx context.Context) (bool, error) {
	conn, err := c.dial(ctx)
	if err != nil {
		return false, err
	}
	defer conn.CloseNow()
	conn.SetReadLimit(maxMessageBytes)
	leases, err := c.handshake(ctx, conn)
	if err != nil {
		return false, err
	}
	now := c.clock()
	timings := make(map[string]leaseTiming, len(leases))
	for serviceName, lease := range leases {
		timing := c.leaseTimingFor(lease, now)
		timings[serviceName] = timing
		c.setRotationDeadline(serviceName, timing)
	}
	session := &connectionSession{
		conn:       conn,
		leases:     leases,
		timings:    timings,
		registered: make(map[string]registeredEndpoint),
	}
	if err := c.activate(ctx, session); err != nil {
		return true, err
	}
	defer c.deactivate(session)
	return true, c.serve(ctx, session)
}

func (c *Client) dial(ctx context.Context) (*websocket.Conn, error) {
	dialCtx, cancel := context.WithTimeout(ctx, c.dialTimeout)
	defer cancel()
	header := http.Header{}
	header.Set("Authorization", "Bearer "+string(c.token))
	conn, response, err := websocket.Dial(dialCtx, c.endpoint, &websocket.DialOptions{
		HTTPHeader: header,
		HTTPClient: c.httpClient,
	})
	if err != nil {
		if response != nil {
			return nil, handshakeFailure(response)
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, fmt.Errorf("dial agent endpoint: %w", err)
	}
	return conn, nil
}

func handshakeFailure(response *http.Response) error {
	switch response.StatusCode {
	case http.StatusRequestTimeout, http.StatusTooManyRequests:
		return fmt.Errorf("agent handshake failed: HTTP %s", response.Status)
	}
	if response.StatusCode >= 400 && response.StatusCode < 500 {
		return &HandshakeError{StatusCode: response.StatusCode, Status: response.Status}
	}
	return fmt.Errorf("agent handshake failed: HTTP %s", response.Status)
}

func (c *Client) handshake(ctx context.Context, conn *websocket.Conn) (map[string]Lease, error) {
	leases := make(map[string]Lease, len(c.services))
	for _, service := range c.services {
		if c.isDisabled(service.Name) {
			continue
		}
		payload, err := encodeManifest(service)
		if err != nil {
			return nil, &ProtocolError{Reason: err.Error()}
		}
		if err := conn.Write(ctx, websocket.MessageText, payload); err != nil {
			if closeErr := closeAfterWriteFailure(ctx, conn, err); closeErr != nil {
				return nil, closeErr
			}
			return nil, classifyConnectionError(ctx, err)
		}
		lease, err := readAdmission(ctx, conn, service.Name)
		if err != nil {
			return nil, err
		}
		leases[service.Name] = lease
		if c.onAdmitted != nil {
			c.onAdmitted(service.Name, lease)
		}
	}
	return leases, nil
}

func closeAfterWriteFailure(ctx context.Context, conn *websocket.Conn, writeErr error) error {
	if websocket.CloseStatus(writeErr) != -1 {
		return classifyConnectionError(ctx, writeErr)
	}
	if ctx.Err() != nil {
		return ctx.Err()
	}
	readCtx, cancel := context.WithTimeout(ctx, handshakeCloseReadTimeout)
	defer cancel()
	_, _, readErr := conn.Read(readCtx)
	if websocket.CloseStatus(readErr) != -1 {
		return classifyConnectionError(ctx, readErr)
	}
	if ctx.Err() != nil {
		return ctx.Err()
	}
	return nil
}

func readAdmission(ctx context.Context, conn *websocket.Conn, service string) (Lease, error) {
	messageType, payload, err := conn.Read(ctx)
	if err != nil {
		return Lease{}, classifyConnectionError(ctx, err)
	}
	if messageType != websocket.MessageText {
		return Lease{}, &ProtocolError{Reason: "server sent a non-text frame"}
	}
	return parseAdmissionFrame(payload, service)
}

func (c *Client) serve(ctx context.Context, session *connectionSession) error {
	runCtx, cancel := context.WithCancel(ctx)
	failures := make(chan error, 8)
	reportFailure := func(err error) {
		if runCtx.Err() != nil {
			return
		}
		select {
		case failures <- err:
		default:
		}
		cancel()
	}
	var wg sync.WaitGroup
	defer func() {
		cancel()
		wg.Wait()
	}()
	if c.pingInterval > 0 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			c.pingLoop(runCtx, session.conn, reportFailure)
		}()
	}
	for _, service := range c.services {
		name := service.Name
		lease, admitted := session.leases[name]
		if !admitted || c.isDisabled(name) {
			continue
		}
		timing := session.timings[name]
		wg.Add(1)
		go func() {
			defer wg.Done()
			c.heartbeatLoop(runCtx, session, name, lease, timing, reportFailure)
		}()
	}
	for {
		messageType, payload, err := session.conn.Read(runCtx)
		if err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			select {
			case failure := <-failures:
				return failure
			default:
			}
			return classifyConnectionError(ctx, err)
		}
		if messageType != websocket.MessageText {
			return &ProtocolError{Reason: "server sent a non-text frame"}
		}
		action, err := parseServerFrame(payload)
		if err != nil {
			return err
		}
		switch {
		case action.stopService != "":
			if err := c.stopServiceAndAcknowledge(runCtx, session, action); err != nil {
				return classifyConnectionError(ctx, err)
			}
		case action.command == "rotate-now" || action.command == "supervise":
			wg.Add(1)
			go func(command serverAction) {
				defer wg.Done()
				c.executeCommand(runCtx, session, command)
			}(action)
		case action.leaseRequest != nil:
			request := *action.leaseRequest
			wg.Add(1)
			go func() {
				defer wg.Done()
				c.handleLeaseRequest(runCtx, session, request)
			}()
		}
	}
}

func (c *Client) executeCommand(
	ctx context.Context,
	session *connectionSession,
	action serverAction) {
	var err error
	if action.command == "supervise" {
		err = c.superviseService(ctx, session, action)
	} else {
		err = c.rotateService(ctx, session, action)
	}
	if err != nil && ctx.Err() == nil {
		c.reportTunnelError(action.service, err)
	}
}

func (c *Client) activate(ctx context.Context, session *connectionSession) error {
	c.mu.Lock()
	c.session = session
	c.mu.Unlock()
	for _, service := range c.services {
		if service.OnDemand || c.isDisabled(service.Name) {
			continue
		}
		lease, admitted := session.leases[service.Name]
		if !admitted {
			continue
		}
		if err := c.applyArmedLease(service, lease); err != nil {
			return &ProtocolError{Reason: fmt.Sprintf("arm lease for %s: %v", service.Name, err)}
		}
		c.mu.Lock()
		attempt := c.current[service.Name]
		c.mu.Unlock()
		if attempt != nil {
			attempt.supervisor.Start(ctx)
		}
	}
	for _, service := range c.services {
		if service.OnDemand || c.isDisabled(service.Name) {
			continue
		}
		if _, admitted := session.leases[service.Name]; !admitted {
			continue
		}
		if err := c.registerCurrentService(ctx, service.Name); err != nil {
			c.reportTunnelError(service.Name, err)
			return err
		}
	}
	return nil
}

func (c *Client) deactivate(session *connectionSession) {
	c.mu.Lock()
	if c.session == session {
		c.session = nil
	}
	c.mu.Unlock()
}

func (c *Client) isDisabled(service string) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.disabled[service]
}

func (c *Client) hasActiveSession() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.session != nil
}

func (c *Client) stopServiceAndAcknowledge(
	ctx context.Context,
	session *connectionSession,
	action serverAction) error {
	c.mu.Lock()
	c.disabled[action.stopService] = true
	delete(c.endpoints, action.stopService)
	delete(c.endpointTokens, action.stopService)
	delete(c.current, action.stopService)
	if deadline := c.deadlines[action.stopService]; deadline != nil {
		deadline.active = false
		deadline.version++
	}
	if c.session == session {
		delete(session.registered, action.stopService)
	}
	var stopping []*tunnelAttempt
	for token, attempt := range c.attempts {
		if attempt.service.Name == action.stopService {
			stopping = append(stopping, attempt)
			delete(c.attempts, token)
		}
	}
	c.mu.Unlock()
	c.wakeDeadline(action.stopService)
	for _, attempt := range stopping {
		if attempt.pending {
			attempt.signalReady(errors.New("service revoked"))
		}
		attempt.supervisor.Stop()
	}
	payload, err := encodeCommandAck(action.commandID, action.stopService)
	if err != nil {
		return err
	}
	return c.writeSessionText(ctx, session, payload)
}

func (c *Client) onAttemptEndpoint(token uint64, ctx context.Context, endpoint tunnel.Endpoint) {
	c.mu.Lock()
	attempt, ok := c.attempts[token]
	if !ok || c.disabled[endpoint.Service] {
		c.mu.Unlock()
		return
	}
	if !attempt.pending && c.current[endpoint.Service] != attempt {
		c.mu.Unlock()
		return
	}
	attempt.endpoint = endpoint
	attempt.hasEndpoint = true
	pending := attempt.pending
	online := c.session != nil
	onDemand := c.serviceConfigs[endpoint.Service].OnDemand
	if !pending || onDemand {
		c.endpoints[endpoint.Service] = endpoint
		c.endpointTokens[endpoint.Service] = token
	}
	c.mu.Unlock()

	if onDemand {
		if pending {
			attempt.signalReady(nil)
		}
		return
	}
	if !online {
		if pending {
			attempt.signalReady(nil)
		}
		return
	}
	err := c.registerEndpoint(ctx, endpoint.Service, endpoint, token)
	if errors.Is(err, errNoActiveSession) || errors.Is(err, errStaleEndpoint) ||
		(err != nil && !c.hasActiveSession()) {
		err = nil
	}
	if err == nil && pending {
		c.mu.Lock()
		if _, ok := c.attempts[token]; ok && !c.disabled[endpoint.Service] {
			c.endpoints[endpoint.Service] = endpoint
			c.endpointTokens[endpoint.Service] = token
		}
		c.mu.Unlock()
	}
	if err != nil {
		if pending {
			attempt.signalReady(err)
			return
		}
		c.reportTunnelError(endpoint.Service, err)
		return
	}
	if pending {
		attempt.signalReady(nil)
	}
}

func (c *Client) onAttemptGone(token uint64, service string) {
	c.mu.Lock()
	attempt, ok := c.attempts[token]
	if !ok {
		c.mu.Unlock()
		return
	}
	attempt.hasEndpoint = false
	if c.endpointTokens[service] == token {
		delete(c.endpoints, service)
		delete(c.endpointTokens, service)
		if c.session != nil {
			delete(c.session.registered, service)
		}
	}
	c.mu.Unlock()
}

func (c *Client) onAttemptRetry(
	token uint64,
	service string,
	failures int,
	delay time.Duration,
	err error) {
	c.mu.Lock()
	attempt, ok := c.attempts[token]
	pendingFailure := ok && attempt.pending && !attempt.hasEndpoint
	c.mu.Unlock()
	if !ok {
		return
	}
	if pendingFailure {
		attempt.signalReady(fmt.Errorf("tunnel %s failed before registration: %w", service, err))
	}
	if c.onTunnelRetry != nil {
		c.onTunnelRetry(service, failures, delay, err)
	}
}

func (c *Client) registerCurrentService(ctx context.Context, service string) error {
	for {
		c.mu.Lock()
		endpoint, ok := c.endpoints[service]
		token := c.endpointTokens[service]
		session := c.session
		c.mu.Unlock()
		if !ok || session == nil {
			return nil
		}
		err := c.registerEndpoint(ctx, service, endpoint, token)
		if errors.Is(err, errStaleEndpoint) {
			continue
		}
		return err
	}
}

func (c *Client) registerEndpoint(
	ctx context.Context,
	service string,
	endpoint tunnel.Endpoint,
	token uint64) error {
	c.mu.Lock()
	session := c.session
	if session == nil || c.disabled[service] {
		c.mu.Unlock()
		return fmt.Errorf("%w for %s", errNoActiveSession, service)
	}
	if _, ok := c.attempts[token]; !ok {
		c.mu.Unlock()
		return fmt.Errorf("tunnel attempt for %s was retired", service)
	}
	c.mu.Unlock()

	session.regMu.Lock()
	defer session.regMu.Unlock()
	c.mu.Lock()
	if c.session != session || c.disabled[service] {
		c.mu.Unlock()
		return fmt.Errorf("%w for %s", errNoActiveSession, service)
	}
	attempt, ok := c.attempts[token]
	if !ok {
		c.mu.Unlock()
		return fmt.Errorf("tunnel attempt for %s was retired", service)
	}
	if !attempt.pending && (c.endpointTokens[service] != token || c.endpoints[service] != endpoint) {
		c.mu.Unlock()
		return errStaleEndpoint
	}
	if previous, done := session.registered[service]; done && previous.endpoint == endpoint && previous.token == token {
		c.mu.Unlock()
		return nil
	}
	c.mu.Unlock()

	payload, err := encodeRegisterFrame(endpoint)
	if err != nil {
		return err
	}
	if err := c.writeSessionText(ctx, session, payload); err != nil {
		return fmt.Errorf("register endpoint for %s: %w", service, err)
	}
	c.mu.Lock()
	if c.session == session {
		session.registered[service] = registeredEndpoint{endpoint: endpoint, token: token}
	}
	c.mu.Unlock()
	if c.onRegistered != nil {
		c.onRegistered(service, endpoint.Address)
	}
	return nil
}

func (c *Client) writeSessionText(
	ctx context.Context,
	session *connectionSession,
	payload []byte) error {
	writeCtx, cancel := context.WithTimeout(ctx, registerWriteTimeout)
	defer cancel()
	session.writeMu.Lock()
	defer session.writeMu.Unlock()
	return session.conn.Write(writeCtx, websocket.MessageText, payload)
}

func (c *Client) reportTunnelError(service string, err error) {
	if c.onTunnelError != nil {
		c.onTunnelError(service, err)
	}
}

func (c *Client) stopAllTunnels() {
	c.mu.Lock()
	attempts := make([]*tunnelAttempt, 0, len(c.attempts))
	for _, attempt := range c.attempts {
		attempts = append(attempts, attempt)
	}
	c.mu.Unlock()
	for _, attempt := range attempts {
		attempt.supervisor.Stop()
	}
}

func (c *Client) pingLoop(
	ctx context.Context,
	conn *websocket.Conn,
	fail func(error)) {
	ticker := time.NewTicker(c.pingInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			pingCtx, pingCancel := context.WithTimeout(ctx, c.pingTimeout)
			err := conn.Ping(pingCtx)
			pingCancel()
			if err != nil {
				if ctx.Err() == nil {
					fail(fmt.Errorf("agent ping failed: %w", err))
				}
				return
			}
		}
	}
}

func classifyConnectionError(ctx context.Context, err error) error {
	if ctx.Err() != nil {
		return ctx.Err()
	}
	code := websocket.CloseStatus(err)
	if code == -1 {
		return fmt.Errorf("agent connection failed: %w", err)
	}
	var closeErr websocket.CloseError
	reason := ""
	if errors.As(err, &closeErr) {
		reason = closeErr.Reason
	}
	if terminalCloseCode(code) {
		return &CloseError{Code: int(code), Reason: reason}
	}
	if reason == "" {
		return fmt.Errorf("agent connection closed with code %d", code)
	}
	return fmt.Errorf("agent connection closed with code %d: %s", code, reason)
}

func terminalCloseCode(code websocket.StatusCode) bool {
	switch code {
	case websocket.StatusProtocolError,
		websocket.StatusUnsupportedData,
		websocket.StatusInvalidFramePayloadData,
		websocket.StatusPolicyViolation,
		websocket.StatusMessageTooBig,
		websocket.StatusMandatoryExtension:
		return true
	}
	return code >= 4000 && code <= 4999
}

func agentEndpointURL(raw string) (string, error) {
	normalized, err := config.NormalizeDirectoryURL(raw)
	if err != nil {
		return "", fmt.Errorf("invalid directoryUrl: %w", err)
	}
	parsed, err := url.Parse(normalized)
	if err != nil {
		return "", fmt.Errorf("invalid directoryUrl: %w", err)
	}
	switch parsed.Scheme {
	case "https":
		parsed.Scheme = "wss"
	case "http":
		parsed.Scheme = "ws"
	default:
		return "", fmt.Errorf("invalid directoryUrl scheme %q", parsed.Scheme)
	}
	parsed.Path = agentPath
	return parsed.String(), nil
}
