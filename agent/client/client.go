package client

import (
	"context"
	"errors"
	"fmt"
	"math/rand/v2"
	"net/http"
	"net/url"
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
	handshakeCloseReadTimeout = 2 * time.Second
	registerWriteTimeout      = 5 * time.Second
)

// Options tune the agent connection lifecycle. Zero values select defaults;
// a negative PingInterval disables client pings.
type Options struct {
	Backoff       Backoff
	DialTimeout   time.Duration
	PingInterval  time.Duration
	PingTimeout   time.Duration
	OnAdmitted    func(service string, lease Lease)
	OnRetry       func(attempt int, delay time.Duration, err error)
	OnRegistered  func(service, endpoint string)
	OnTunnelRetry func(service string, attempt int, delay time.Duration, err error)
	OnTunnelError func(service string, err error)
	HTTPClient    *http.Client
	Random        func() float64
	Tunnel        tunnel.Options
}

// Client holds one gadget's authenticated WSS control connection.
type Client struct {
	services      []config.Service
	token         config.Token
	endpoint      string
	backoff       Backoff
	dialTimeout   time.Duration
	pingInterval  time.Duration
	pingTimeout   time.Duration
	onAdmitted    func(string, Lease)
	onRetry       func(int, time.Duration, error)
	onRegistered  func(service, endpoint string)
	onTunnelRetry func(service string, attempt int, delay time.Duration, err error)
	onTunnelError func(service string, err error)
	httpClient    *http.Client
	random        func() float64
	supervisors   map[string]*tunnel.Supervisor

	mu        sync.Mutex
	session   *connectionSession
	endpoints map[string]tunnel.Endpoint
	disabled  map[string]bool
}

type connectionSession struct {
	conn       *websocket.Conn
	leases     map[string]Lease
	writeMu    sync.Mutex
	regMu      sync.Mutex
	registered map[string]tunnel.Endpoint
}

// New validates the configuration and prepares the WSS client. No connection is made until Run.
func New(cfg config.Config, opts Options) (*Client, error) {
	if err := cfg.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent config: %w", err)
	}
	if err := cfg.Token.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent token: %w", err)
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
	random := opts.Random
	if random == nil {
		random = rand.Float64
	}
	client := &Client{
		services:      append([]config.Service(nil), cfg.Services...),
		token:         cfg.Token,
		endpoint:      endpoint,
		backoff:       backoff,
		dialTimeout:   dialTimeout,
		pingInterval:  pingInterval,
		pingTimeout:   pingTimeout,
		onAdmitted:    opts.OnAdmitted,
		onRetry:       opts.OnRetry,
		onRegistered:  opts.OnRegistered,
		onTunnelRetry: opts.OnTunnelRetry,
		onTunnelError: opts.OnTunnelError,
		httpClient:    opts.HTTPClient,
		random:        random,
		supervisors:   make(map[string]*tunnel.Supervisor, len(cfg.Services)),
		endpoints:     make(map[string]tunnel.Endpoint),
		disabled:      make(map[string]bool),
	}
	callbacks := tunnel.Callbacks{
		OnEndpoint: client.onTunnelEndpoint,
		OnGone:     client.onTunnelGone,
		OnRetry: func(service string, attempt int, delay time.Duration, err error) {
			if client.onTunnelRetry != nil {
				client.onTunnelRetry(service, attempt, delay, err)
			}
		},
	}
	for _, service := range client.services {
		supervisor, err := tunnel.NewSupervisor(service, opts.Tunnel, callbacks)
		if err != nil {
			return nil, fmt.Errorf("service %s: %w", service.Name, err)
		}
		client.supervisors[service.Name] = supervisor
	}
	return client, nil
}

// Run connects, declares every configured manifest, serves the connection, and
// reconnects with backoff after transport drops. Terminal refusals and protocol
// failures stop Run instead of retrying.
func (c *Client) Run(ctx context.Context) error {
	if ctx == nil {
		return errors.New("context must not be nil")
	}
	runCtx, cancel := context.WithCancel(ctx)
	defer func() {
		cancel()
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
	session := &connectionSession{
		conn:       conn,
		leases:     leases,
		registered: make(map[string]tunnel.Endpoint),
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
	defer cancel()
	pingFailure := make(chan error, 1)
	if c.pingInterval > 0 {
		go c.pingLoop(runCtx, session.conn, pingFailure, cancel)
	}
	for {
		messageType, payload, err := session.conn.Read(runCtx)
		if err != nil {
			select {
			case err := <-pingFailure:
				if ctx.Err() != nil {
					return ctx.Err()
				}
				return err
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
		if action.stopService != "" {
			if err := c.stopServiceAndAcknowledge(ctx, session, action); err != nil {
				return classifyConnectionError(ctx, err)
			}
		}
	}
}

func (c *Client) activate(ctx context.Context, session *connectionSession) error {
	c.mu.Lock()
	c.session = session
	c.mu.Unlock()
	for _, service := range c.services {
		if c.isDisabled(service.Name) {
			continue
		}
		if _, admitted := session.leases[service.Name]; !admitted {
			continue
		}
		c.supervisors[service.Name].Start(ctx)
	}
	for _, service := range c.services {
		if c.isDisabled(service.Name) {
			continue
		}
		if _, admitted := session.leases[service.Name]; !admitted {
			continue
		}
		if err := c.registerService(ctx, service.Name); err != nil {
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

func (c *Client) stopServiceAndAcknowledge(
	ctx context.Context,
	session *connectionSession,
	action serverAction) error {
	c.mu.Lock()
	c.disabled[action.stopService] = true
	delete(c.endpoints, action.stopService)
	supervisor := c.supervisors[action.stopService]
	c.mu.Unlock()
	if supervisor != nil {
		supervisor.Stop()
	}
	payload, err := encodeCommandAck(action.commandID, action.stopService)
	if err != nil {
		return err
	}
	return c.writeSessionText(ctx, session, payload)
}

func (c *Client) onTunnelEndpoint(ctx context.Context, endpoint tunnel.Endpoint) {
	c.mu.Lock()
	if c.disabled[endpoint.Service] {
		c.mu.Unlock()
		return
	}
	c.endpoints[endpoint.Service] = endpoint
	c.mu.Unlock()
	if err := c.registerService(ctx, endpoint.Service); err != nil {
		c.reportTunnelError(endpoint.Service, err)
	}
}

func (c *Client) onTunnelGone(service string) {
	c.mu.Lock()
	delete(c.endpoints, service)
	if c.session != nil {
		delete(c.session.registered, service)
	}
	c.mu.Unlock()
}

func (c *Client) registerService(ctx context.Context, service string) error {
	c.mu.Lock()
	session := c.session
	if session == nil || c.disabled[service] {
		c.mu.Unlock()
		return nil
	}
	if _, ok := c.endpoints[service]; !ok {
		c.mu.Unlock()
		return nil
	}
	c.mu.Unlock()

	session.regMu.Lock()
	defer session.regMu.Unlock()
	c.mu.Lock()
	if c.session != session || c.disabled[service] {
		c.mu.Unlock()
		return nil
	}
	endpoint, ok := c.endpoints[service]
	if !ok {
		c.mu.Unlock()
		return nil
	}
	if previous, done := session.registered[service]; done && previous == endpoint {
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
		session.registered[service] = endpoint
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
	for _, supervisor := range c.supervisors {
		supervisor.Stop()
	}
}

func (c *Client) pingLoop(
	ctx context.Context,
	conn *websocket.Conn,
	failures chan<- error,
	cancel context.CancelFunc) {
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
					select {
					case failures <- fmt.Errorf("agent ping failed: %w", err):
					default:
					}
					cancel()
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
