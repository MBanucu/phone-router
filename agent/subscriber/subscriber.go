package subscriber

import (
	"context"
	"errors"
	"fmt"
	"math/rand/v2"
	"net/http"
	"net/url"
	"strings"
	"time"

	"github.com/MBanucu/phone-router/agent/client"
	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/resolve"
	"github.com/coder/websocket"
)

const (
	eventsPath                = "/_events"
	maxMessageBytes           = 1 << 20
	defaultDialTimeout        = 10 * time.Second
	defaultPingInterval       = 30 * time.Second
	defaultPingTimeout        = 10 * time.Second
	defaultPollInterval       = 5 * time.Second
	handshakeCloseReadTimeout = 2 * time.Second
)

// Options tune the subscriber daemon. Zero values select defaults; a negative
// PingInterval disables client pings.
type Options struct {
	CachePath    string
	Backoff      client.Backoff
	DialTimeout  time.Duration
	PingInterval time.Duration
	PingTimeout  time.Duration
	PollInterval time.Duration
	StaleAfter   time.Duration
	HTTPClient   *http.Client
	Random       func() float64
	Now          func() time.Time
	OnApplied    func(Entry)
	OnRemoved    func(string)
	OnAck        func(Ack)
	OnWarning    func(string)
	OnRetry      func(attempt int, delay time.Duration, err error)
}

// Subscriber keeps a local services cache in sync via /_events with pull fallback.
type Subscriber struct {
	services        []string
	token           config.Token
	endpoint        string
	store           *store
	lookup          *resolve.Client
	backoff         client.Backoff
	dialTimeout     time.Duration
	pingInterval    time.Duration
	pingTimeout     time.Duration
	pollInterval    time.Duration
	staleAfter      time.Duration
	httpClient      *http.Client
	random          func() float64
	now             func() time.Time
	onApplied       func(Entry)
	onRemoved       func(string)
	onAck           func(Ack)
	onWarning       func(string)
	onRetry         func(int, time.Duration, error)
	startupWarnings []string
}

// New validates configuration, loads any existing cache and prepares the daemon.
func New(cfg config.Config, opts Options) (*Subscriber, error) {
	if err := cfg.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent config: %w", err)
	}
	if err := cfg.Token.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent token: %w", err)
	}
	if len(cfg.Services) == 0 {
		return nil, errors.New("invalid agent config: services are required for daemon mode")
	}
	if strings.TrimSpace(opts.CachePath) == "" {
		return nil, errors.New("cache path is required")
	}
	endpoint, err := eventsEndpointURL(cfg.DirectoryURL)
	if err != nil {
		return nil, err
	}
	backoff := opts.Backoff
	if backoff == (client.Backoff{}) {
		backoff = client.DefaultBackoff()
	}
	if backoff.Initial <= 0 || backoff.Max < backoff.Initial || backoff.Multiplier < 1 ||
		backoff.Jitter < 0 || backoff.Jitter > 1 {
		return nil, errors.New("invalid backoff")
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
	pollInterval := opts.PollInterval
	if pollInterval == 0 {
		pollInterval = defaultPollInterval
	} else if pollInterval < 0 {
		return nil, errors.New("poll interval must not be negative")
	}
	staleAfter := opts.StaleAfter
	if staleAfter == 0 {
		staleAfter = DefaultStaleAfter
	} else if staleAfter < 0 {
		return nil, errors.New("stale threshold must not be negative")
	}
	random := opts.Random
	if random == nil {
		random = rand.Float64
	}
	now := opts.Now
	if now == nil {
		now = time.Now
	}
	store, err := newStore(opts.CachePath, now)
	if err != nil {
		return nil, err
	}
	lookup, err := resolve.NewClient(cfg.DirectoryURL, string(cfg.Token), resolve.DefaultTimeout)
	if err != nil {
		return nil, err
	}
	services := make([]string, 0, len(cfg.Services))
	for _, service := range cfg.Services {
		services = append(services, service.Name)
	}
	view := store.view(now(), staleAfter)
	return &Subscriber{
		services:        services,
		token:           cfg.Token,
		endpoint:        endpoint,
		store:           store,
		lookup:          lookup,
		backoff:         backoff,
		dialTimeout:     dialTimeout,
		pingInterval:    pingInterval,
		pingTimeout:     pingTimeout,
		pollInterval:    pollInterval,
		staleAfter:      staleAfter,
		httpClient:      opts.HTTPClient,
		random:          random,
		now:             now,
		onApplied:       opts.OnApplied,
		onRemoved:       opts.OnRemoved,
		onAck:           opts.OnAck,
		onWarning:       opts.OnWarning,
		onRetry:         opts.OnRetry,
		startupWarnings: view.Warnings,
	}, nil
}

// Run subscribes over /_events, falls back to polling /_resolve while WSS is down,
// and reconnects with exponential backoff and jitter.
func (s *Subscriber) Run(ctx context.Context) error {
	if ctx == nil {
		return errors.New("context must not be nil")
	}
	for _, warning := range s.startupWarnings {
		s.warn(warning)
	}
	attempt := 0
	for {
		established, err := s.runOnce(ctx)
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
		delay := s.backoff.Delay(attempt, s.random())
		if s.onRetry != nil {
			s.onRetry(attempt, delay, err)
		}
		if err := s.pullUntil(ctx, delay); err != nil {
			return err
		}
	}
}

func (s *Subscriber) runOnce(ctx context.Context) (bool, error) {
	conn, err := s.dial(ctx)
	if err != nil {
		return false, err
	}
	defer conn.CloseNow()
	conn.SetReadLimit(maxMessageBytes)
	subscribe, err := encodeSubscribe(s.services, s.store.since())
	if err != nil {
		return false, err
	}
	if err := conn.Write(ctx, websocket.MessageText, subscribe); err != nil {
		if closeErr := closeAfterWriteFailure(ctx, conn, err); closeErr != nil {
			return false, closeErr
		}
		return false, classifyConnectionError(ctx, err)
	}
	return s.serve(ctx, conn)
}

func (s *Subscriber) dial(ctx context.Context) (*websocket.Conn, error) {
	dialCtx, cancel := context.WithTimeout(ctx, s.dialTimeout)
	defer cancel()
	header := http.Header{}
	header.Set("Authorization", "Bearer "+string(s.token))
	conn, response, err := websocket.Dial(dialCtx, s.endpoint, &websocket.DialOptions{
		HTTPHeader: header,
		HTTPClient: s.httpClient,
	})
	if err != nil {
		if response != nil {
			return nil, handshakeFailure(response)
		}
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		return nil, fmt.Errorf("dial events endpoint: %w", err)
	}
	return conn, nil
}

func handshakeFailure(response *http.Response) error {
	switch response.StatusCode {
	case http.StatusUnauthorized, http.StatusForbidden, http.StatusBadRequest:
		return &HandshakeError{StatusCode: response.StatusCode, Status: response.Status}
	default:
		return fmt.Errorf("events handshake failed: HTTP %s", response.Status)
	}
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

func (s *Subscriber) serve(ctx context.Context, conn *websocket.Conn) (bool, error) {
	runCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	pingFailure := make(chan error, 1)
	if s.pingInterval > 0 {
		go s.pingLoop(runCtx, conn, pingFailure, cancel)
	}
	subscribed := false
	snapshotted := false
	established := false
	for {
		messageType, payload, err := conn.Read(runCtx)
		if err != nil {
			select {
			case pingErr := <-pingFailure:
				if ctx.Err() != nil {
					return established, ctx.Err()
				}
				return established, pingErr
			default:
			}
			return established, classifyConnectionError(ctx, err)
		}
		if messageType != websocket.MessageText {
			return established, &ProtocolError{Reason: "server sent a non-text frame"}
		}
		frame, err := parseServerFrame(payload)
		if err != nil {
			return established, err
		}
		switch frame.Type {
		case "subscribed":
			if subscribed {
				return established, &ProtocolError{Reason: "duplicate subscribed frame"}
			}
			if !sameServices(frame.Services, s.services) {
				return established, &ProtocolError{
					Reason: "subscribed services do not match the configured subscription",
				}
			}
			subscribed = true
		case "snapshot":
			if !subscribed || snapshotted {
				return established, &ProtocolError{
					Reason: "snapshot must follow subscribed exactly once",
				}
			}
			if err := s.validateSnapshotServices(frame.Snapshot); err != nil {
				return established, err
			}
			result, err := s.store.applySnapshot(frame.Snapshot)
			if err != nil {
				return established, err
			}
			s.notify(result)
			snapshotted = true
			established = true
		default:
			if !snapshotted || frame.Event == nil {
				return established, &ProtocolError{
					Reason: "event arrived before the snapshot",
				}
			}
			if !s.watches(frame.Event.Service) {
				return established, &ProtocolError{
					Reason: "event for an unsubscribed service",
				}
			}
			result, err := s.store.applyEvent(*frame.Event)
			if err != nil {
				return established, err
			}
			s.notify(result)
			if result.Ack != nil {
				if err := s.sendAck(runCtx, conn, *result.Ack); err != nil {
					return established, err
				}
			}
		}
	}
}

func (s *Subscriber) sendAck(ctx context.Context, conn *websocket.Conn, ack Ack) error {
	payload, err := encodeAck(ack)
	if err != nil {
		return err
	}
	if err := conn.Write(ctx, websocket.MessageText, payload); err != nil {
		if closeErr := closeAfterWriteFailure(ctx, conn, err); closeErr != nil {
			return closeErr
		}
		return classifyConnectionError(ctx, err)
	}
	if s.onAck != nil {
		s.onAck(ack)
	}
	return nil
}

func (s *Subscriber) notify(result ApplyResult) {
	if !result.Applied {
		return
	}
	for _, entry := range result.Changes {
		if s.onApplied != nil {
			s.onApplied(entry)
		}
	}
	for _, service := range result.Removed {
		if s.onRemoved != nil {
			s.onRemoved(service)
		}
	}
}

func (s *Subscriber) validateSnapshotServices(services []SnapshotService) error {
	requested := make(map[string]bool, len(s.services))
	for _, service := range s.services {
		requested[service] = true
	}
	got := make(map[string]bool, len(services))
	for _, entry := range services {
		if !requested[entry.Service] {
			return &ProtocolError{Reason: "snapshot included an unsubscribed service"}
		}
		got[entry.Service] = true
	}
	if len(got) != len(requested) {
		return &ProtocolError{Reason: "snapshot is missing a subscribed service"}
	}
	return nil
}

func (s *Subscriber) watches(service string) bool {
	for _, watched := range s.services {
		if watched == service {
			return true
		}
	}
	return false
}

func (s *Subscriber) pingLoop(
	ctx context.Context,
	conn *websocket.Conn,
	failures chan<- error,
	cancel context.CancelFunc) {
	ticker := time.NewTicker(s.pingInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			pingCtx, pingCancel := context.WithTimeout(ctx, s.pingTimeout)
			err := conn.Ping(pingCtx)
			pingCancel()
			if err != nil {
				if ctx.Err() == nil {
					select {
					case failures <- fmt.Errorf("subscriber ping failed: %w", err):
					default:
					}
					cancel()
				}
				return
			}
		}
	}
}

func (s *Subscriber) pullUntil(ctx context.Context, delay time.Duration) error {
	deadline := time.Now().Add(delay)
	for {
		if err := s.pollOnce(ctx); err != nil {
			return err
		}
		remaining := time.Until(deadline)
		if remaining <= 0 {
			return nil
		}
		wait := s.pollInterval
		if wait > remaining {
			wait = remaining
		}
		if err := waitForRetry(ctx, wait); err != nil {
			return err
		}
	}
}

func (s *Subscriber) pollOnce(ctx context.Context) error {
	for _, service := range s.services {
		if ctx.Err() != nil {
			return ctx.Err()
		}
		lookup, err := s.lookup.LookupContext(ctx, service)
		if err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			if errors.Is(err, resolve.ErrAuth) {
				return err
			}
			if errors.Is(err, resolve.ErrNotFound) {
				s.warn(fmt.Sprintf("pull %s: not found; keeping cached entry until it expires", service))
				continue
			}
			s.warn(fmt.Sprintf("pull %s: %v", service, err))
			continue
		}
		result, err := s.store.applyLookup(lookup)
		if err != nil {
			return err
		}
		s.notify(result)
	}
	return nil
}

func (s *Subscriber) warn(message string) {
	if s.onWarning != nil {
		s.onWarning(message)
	}
}

func sameServices(got, expected []string) bool {
	if len(got) != len(expected) {
		return false
	}
	set := make(map[string]bool, len(got))
	for _, service := range got {
		set[service] = true
	}
	for _, service := range expected {
		if !set[service] {
			return false
		}
	}
	return true
}

func classifyConnectionError(ctx context.Context, err error) error {
	if ctx.Err() != nil {
		return ctx.Err()
	}
	code := websocket.CloseStatus(err)
	if code == -1 {
		return fmt.Errorf("subscriber connection failed: %w", err)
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
		return fmt.Errorf("subscriber connection closed with code %d", code)
	}
	return fmt.Errorf("subscriber connection closed with code %d: %s", code, reason)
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

func eventsEndpointURL(raw string) (string, error) {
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
	parsed.Path = eventsPath
	return parsed.String(), nil
}

func waitForRetry(ctx context.Context, delay time.Duration) error {
	timer := time.NewTimer(delay)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}
