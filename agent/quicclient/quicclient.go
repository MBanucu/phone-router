// Package quicclient implements the resolver-side QUIC v1/TLS 1.3 client
// for the directory data plane (decision 0168, issue #409).
//
// It dials a publisher QUIC listener, validates the TLS identity and ALPN,
// sends the PRQ1 PROBE and DATA stream headers, and relays opaque bytes in
// both directions while preserving half-close. It also provides the fallback
// selection helpers and bounded negative transport memory used before any
// client bytes are sent.
package quicclient

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"time"

	"github.com/MBanucu/phone-router/agent/quicstream"
	"github.com/MBanucu/phone-router/agent/quictransport"
	"github.com/MBanucu/phone-router/agent/resolve"
	"github.com/quic-go/quic-go"
)

const (
	// ModeAuto tries QUIC candidates first and falls back to TCP.
	ModeAuto = "auto"
	// ModeOff ignores QUIC candidates.
	ModeOff = "off"
	// ModeRequire uses QUIC and never falls back to TCP.
	ModeRequire = "require"

	defaultDialTimeout  = 5 * time.Second
	defaultProbeTimeout = 5 * time.Second
	defaultIdleTimeout  = quictransport.DefaultIdleTimeout

	// DefaultNegativeMemoryTTL is the bounded negative transport memory.
	DefaultNegativeMemoryTTL = 30 * time.Second
)

// Config configures a resolver QUIC client.
type Config struct {
	// RootCAs verifies the publisher certificate. Nil uses system roots.
	RootCAs *x509.CertPool
	// IdleTimeout bounds idle QUIC connections.
	IdleTimeout time.Duration
	// DialTimeout bounds connection establishment.
	DialTimeout time.Duration
	// ProbeTimeout bounds one PROBE stream exchange.
	ProbeTimeout time.Duration
}

// Client dials and reuses QUIC connections to publisher listeners.
type Client struct {
	rootCAs      *x509.CertPool
	idleTimeout  time.Duration
	dialTimeout  time.Duration
	probeTimeout time.Duration

	mutex sync.Mutex
	conns map[string]*quic.Conn
}

// New validates the configuration and builds a client.
func New(cfg Config) (*Client, error) {
	return NewClient(cfg)
}

// NewClient validates the configuration and builds a client.
func NewClient(cfg Config) (*Client, error) {
	idleTimeout := cfg.IdleTimeout
	if idleTimeout == 0 {
		idleTimeout = defaultIdleTimeout
	}
	if _, err := quictransport.Config(idleTimeout); err != nil {
		return nil, fmt.Errorf("quic client idle timeout: %w", err)
	}
	dialTimeout := cfg.DialTimeout
	if dialTimeout < 0 {
		return nil, errors.New("quic client dial timeout must be positive")
	}
	if dialTimeout == 0 {
		dialTimeout = defaultDialTimeout
	}
	probeTimeout := cfg.ProbeTimeout
	if probeTimeout < 0 {
		return nil, errors.New("quic client probe timeout must be positive")
	}
	if probeTimeout == 0 {
		probeTimeout = defaultProbeTimeout
	}
	return &Client{
		rootCAs:      cfg.RootCAs,
		idleTimeout:  idleTimeout,
		dialTimeout:  dialTimeout,
		probeTimeout: probeTimeout,
		conns:        make(map[string]*quic.Conn),
	}, nil
}

// Dial establishes or reuses a QUIC connection to addr for serverName.
func (c *Client) Dial(ctx context.Context, addr, serverName string) (*quic.Conn, error) {
	if ctx == nil {
		return nil, errors.New("context must not be nil")
	}
	addr = strings.TrimSpace(addr)
	if addr == "" {
		return nil, errors.New("quic server address is required")
	}
	serverName = strings.TrimSpace(serverName)
	if serverName == "" {
		return nil, errors.New("quic server name is required")
	}
	key := addr + "\x00" + serverName

	c.mutex.Lock()
	if conn, ok := c.conns[key]; ok {
		if conn.Context().Err() == nil {
			c.mutex.Unlock()
			return conn, nil
		}
		delete(c.conns, key)
	}
	c.mutex.Unlock()

	quicConfig, err := quictransport.Config(c.idleTimeout)
	if err != nil {
		return nil, err
	}
	tlsConfig := &tls.Config{
		RootCAs:    c.rootCAs,
		ServerName: serverName,
		NextProtos: []string{quictransport.ALPN},
		MinVersion: tls.VersionTLS13,
	}
	dialContext, cancel := context.WithTimeout(ctx, c.dialTimeout)
	defer cancel()
	conn, err := quic.DialAddr(dialContext, addr, tlsConfig, quicConfig)
	if err != nil {
		return nil, fmt.Errorf("dial quic %s: %w", addr, err)
	}
	c.mutex.Lock()
	c.conns[key] = conn
	c.mutex.Unlock()
	return conn, nil
}

// Close closes all cached QUIC connections.
func (c *Client) Close() error {
	c.mutex.Lock()
	defer c.mutex.Unlock()
	var first error
	for key, conn := range c.conns {
		if err := conn.CloseWithError(0, "client closed"); err != nil && first == nil {
			first = err
		}
		delete(c.conns, key)
	}
	return first
}

// Probe opens a PROBE stream for name and reports whether the origin is
// reachable. It fails closed on any transport, header, TLS or status error.
func (c *Client) Probe(ctx context.Context, conn *quic.Conn, name string) error {
	if conn == nil {
		return errors.New("quic connection is required")
	}
	name = strings.TrimSpace(name)
	if err := validateName(name); err != nil {
		return err
	}
	probeContext, cancel := context.WithTimeout(ctx, c.probeTimeout)
	defer cancel()

	stream, err := conn.OpenStreamSync(probeContext)
	if err != nil {
		return fmt.Errorf("open quic probe stream: %w", err)
	}
	header, err := quicstream.EncodeHeader(quicstream.TypeProbe, name)
	if err != nil {
		stream.CancelWrite(1)
		return err
	}
	if err := writeAll(stream, header); err != nil {
		stream.CancelWrite(1)
		return fmt.Errorf("write quic probe header: %w", err)
	}
	stream.Close()
	status, err := quicstream.ReadProbeStatus(stream)
	if err != nil {
		return fmt.Errorf("read quic probe status: %w", err)
	}
	if status != quicstream.ProbeEstablished {
		return errors.New("quic probe reported origin failure")
	}
	return nil
}

// ProbeAddress dials addr and runs one PROBE exchange for name.
func (c *Client) ProbeAddress(ctx context.Context, addr, name string) error {
	conn, err := c.Dial(ctx, addr, name)
	if err != nil {
		return err
	}
	return c.Probe(ctx, conn, name)
}

// Forward relays client bytes over one DATA stream for name. It sends a fresh
// PROBE first, as required before any client bytes, and fails closed if the
// probe does not establish the origin.
func (c *Client) Forward(ctx context.Context, conn *quic.Conn, name string, client net.Conn) error {
	if client == nil {
		return errors.New("client connection is required")
	}
	if err := c.Probe(ctx, conn, name); err != nil {
		return err
	}
	forwardContext, cancel := context.WithCancel(ctx)
	defer cancel()

	stream, err := conn.OpenStreamSync(forwardContext)
	if err != nil {
		return fmt.Errorf("open quic data stream: %w", err)
	}
	header, err := quicstream.EncodeHeader(quicstream.TypeData, name)
	if err != nil {
		stream.CancelWrite(1)
		return err
	}
	if err := writeAll(stream, header); err != nil {
		stream.CancelWrite(1)
		return fmt.Errorf("write quic data header: %w", err)
	}
	return relayStream(forwardContext, client, stream)
}

// ForwardAddress dials addr and forwards client over QUIC.
func (c *Client) ForwardAddress(ctx context.Context, addr, name string, client net.Conn) error {
	conn, err := c.Dial(ctx, addr, name)
	if err != nil {
		return err
	}
	return c.Forward(ctx, conn, name, client)
}

// ForwardConn is an alias for Forward.
func (c *Client) ForwardConn(ctx context.Context, conn *quic.Conn, name string, client net.Conn) error {
	return c.Forward(ctx, conn, name, client)
}

// ForwardClient is an alias for Forward.
func (c *Client) ForwardClient(ctx context.Context, conn *quic.Conn, name string, client net.Conn) error {
	return c.Forward(ctx, conn, name, client)
}

func validateName(name string) error {
	if name == "" {
		return errors.New("directory name is required")
	}
	_, err := quicstream.EncodeHeader(quicstream.TypeProbe, name)
	return err
}

func writeAll(writer io.Writer, data []byte) error {
	for len(data) > 0 {
		written, err := writer.Write(data)
		if err != nil {
			return err
		}
		if written <= 0 {
			return io.ErrShortWrite
		}
		data = data[written:]
	}
	return nil
}

func relayStream(ctx context.Context, client net.Conn, stream *quic.Stream) error {
	results := make(chan error, 2)
	go func() {
		_, err := io.Copy(stream, client)
		stream.Close()
		results <- err
	}()
	go func() {
		_, err := io.Copy(client, stream)
		closeWrite(client)
		results <- err
	}()

	var firstErr error
	for remaining := 2; remaining > 0; remaining-- {
		select {
		case err := <-results:
			if err != nil && firstErr == nil && !isClosedError(err) {
				firstErr = err
				client.Close()
				stream.Close()
			}
		case <-ctx.Done():
			client.Close()
			stream.Close()
			for ; remaining > 0; remaining-- {
				<-results
			}
			return ctx.Err()
		}
	}
	if firstErr != nil {
		return firstErr
	}
	return nil
}

func closeWrite(conn net.Conn) {
	if closer, ok := conn.(interface{ CloseWrite() error }); ok {
		_ = closer.CloseWrite()
	}
}

func isClosedError(err error) bool {
	return err == nil || errors.Is(err, io.EOF) || errors.Is(err, net.ErrClosed)
}

// TransportKey identifies one QUIC path for negative transport memory.
type TransportKey struct {
	Service    string
	Generation int64
	Address    string
}

// NegativeMemory is bounded, expiry-capped negative transport memory.
type NegativeMemory struct {
	ttl time.Duration
	now func() time.Time

	mutex   sync.Mutex
	entries map[TransportKey]time.Time
}

// NewNegativeMemory builds negative memory with the given TTL.
func NewNegativeMemory(ttl time.Duration) *NegativeMemory {
	if ttl <= 0 {
		ttl = DefaultNegativeMemoryTTL
	}
	return &NegativeMemory{
		ttl:     ttl,
		now:     time.Now,
		entries: make(map[TransportKey]time.Time),
	}
}

// NewNegativeTransportMemory is an alias for NewNegativeMemory.
func NewNegativeTransportMemory(ttl time.Duration) *NegativeMemory {
	return NewNegativeMemory(ttl)
}

// MarkFailure records a pure transport failure for key until the earlier of
// now+TTL or leaseExpiry.
func (m *NegativeMemory) MarkFailure(key TransportKey, leaseExpiry time.Time) {
	m.Mark(key, leaseExpiry)
}

// Mark records a pure transport failure.
func (m *NegativeMemory) Mark(key TransportKey, leaseExpiry time.Time) {
	now := m.now()
	expiresAt := now.Add(m.ttl)
	if !leaseExpiry.IsZero() && leaseExpiry.Before(expiresAt) {
		expiresAt = leaseExpiry
	}
	if !expiresAt.After(now) {
		return
	}
	m.mutex.Lock()
	defer m.mutex.Unlock()
	m.entries[key] = expiresAt
}

// Blocked reports whether key is in negative transport memory.
func (m *NegativeMemory) Blocked(key TransportKey) bool {
	return m.IsBlocked(key)
}

// IsBlocked reports whether key is in negative transport memory.
func (m *NegativeMemory) IsBlocked(key TransportKey) bool {
	now := m.now()
	m.mutex.Lock()
	defer m.mutex.Unlock()
	expiresAt, ok := m.entries[key]
	if !ok {
		return false
	}
	if !now.Before(expiresAt) {
		delete(m.entries, key)
		return false
	}
	return true
}

// Clear removes all entries.
func (m *NegativeMemory) Clear() {
	m.mutex.Lock()
	defer m.mutex.Unlock()
	m.entries = make(map[TransportKey]time.Time)
}

// ClearService removes entries for one service.
func (m *NegativeMemory) ClearService(service string) {
	m.mutex.Lock()
	defer m.mutex.Unlock()
	for key := range m.entries {
		if key.Service == service {
			delete(m.entries, key)
		}
	}
}

// ClearGeneration removes entries for one service generation.
func (m *NegativeMemory) ClearGeneration(service string, generation int64) {
	m.mutex.Lock()
	defer m.mutex.Unlock()
	for key := range m.entries {
		if key.Service == service && key.Generation == generation {
			delete(m.entries, key)
		}
	}
}

// ModeAllowsQUIC reports whether QUIC may be attempted for mode.
func ModeAllowsQUIC(mode string, egressProxyConfigured bool) (bool, error) {
	switch strings.ToLower(strings.TrimSpace(mode)) {
	case "", ModeAuto:
		if egressProxyConfigured {
			return false, nil
		}
		return true, nil
	case ModeOff:
		return false, nil
	case ModeRequire:
		if egressProxyConfigured {
			return false, errors.New("QUIC is required but an egress proxy is configured")
		}
		return true, nil
	default:
		return false, fmt.Errorf("unknown quic mode %q", mode)
	}
}

// QUICCandidates returns candidates whose address uses the quic scheme.
func QUICCandidates(lookup resolve.Lookup) []resolve.Candidate {
	candidates := make([]resolve.Candidate, 0)
	for _, candidate := range lookup.Candidates {
		if isQUICCandidate(candidate) {
			candidates = append(candidates, candidate)
		}
	}
	return candidates
}

// FirstQUICCandidate returns the first QUIC candidate in returned order.
func FirstQUICCandidate(lookup resolve.Lookup) (resolve.Candidate, bool) {
	for _, candidate := range lookup.Candidates {
		if isQUICCandidate(candidate) {
			return candidate, true
		}
	}
	return resolve.Candidate{}, false
}

// QUICAddress converts a quic:// candidate to a dialable host:port.
func QUICAddress(candidate resolve.Candidate) (string, error) {
	return quicAddress(candidate.Address)
}

func isQUICCandidate(candidate resolve.Candidate) bool {
	return strings.HasPrefix(strings.ToLower(strings.TrimSpace(candidate.Address)), "quic://")
}

func quicAddress(raw string) (string, error) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return "", errors.New("quic address is required")
	}
	if !strings.HasPrefix(strings.ToLower(raw), "quic://") {
		// Allow a bare host:port as a convenience for tests.
		host, port, err := net.SplitHostPort(raw)
		if err == nil && host != "" && port != "" {
			return net.JoinHostPort(host, port), nil
		}
		return "", errors.New("quic address must use quic://")
	}
	trimmed := raw[len("quic://"):]
	if trimmed == "" {
		return "", errors.New("quic address is missing host")
	}
	// Split off path/query/fragment if present.
	if slash := strings.IndexAny(trimmed, "/?#"); slash >= 0 {
		trimmed = trimmed[:slash]
	}
	if trimmed == "" {
		return "", errors.New("quic address is missing host")
	}
	if strings.Contains(trimmed, "@") {
		return "", errors.New("quic address must not include userinfo")
	}
	host := trimmed
	port := ""
	if strings.Count(trimmed, ":") > 1 && !strings.HasPrefix(trimmed, "[") {
		// IPv6 without brackets is ambiguous; require brackets.
		return "", errors.New("quic address IPv6 host must be bracketed")
	}
	if strings.HasPrefix(trimmed, "[") {
		end := strings.IndexByte(trimmed, ']')
		if end < 0 {
			return "", errors.New("quic address has invalid IPv6 host")
		}
		host = trimmed[:end+1]
		rest := trimmed[end+1:]
		if rest != "" {
			if !strings.HasPrefix(rest, ":") {
				return "", errors.New("quic address has invalid port")
			}
			port = rest[1:]
		}
	} else {
		if last := strings.LastIndexByte(trimmed, ':'); last >= 0 {
			// Distinguish host:port from an IPv6 zone-less address.
			if strings.Count(trimmed, ":") == 1 {
				host = trimmed[:last]
				port = trimmed[last+1:]
			}
		}
	}
	if host == "" || host == "[]" {
		return "", errors.New("quic address is missing host")
	}
	if port == "" {
		port = "443"
	}
	if err := validatePort(port); err != nil {
		return "", err
	}
	// Normalize host case.
	normalizedHost := host
	if !strings.HasPrefix(host, "[") {
		normalizedHost = strings.ToLower(host)
	}
	return net.JoinHostPort(normalizedHost, port), nil
}

func validatePort(port string) error {
	if port == "" {
		return errors.New("port is required")
	}
	for _, c := range port {
		if c < '0' || c > '9' {
			return errors.New("port must be numeric")
		}
	}
	value := 0
	for _, c := range port {
		value = value*10 + int(c-'0')
		if value > 65535 {
			return errors.New("port must be between 1 and 65535")
		}
	}
	if value < 1 {
		return errors.New("port must be between 1 and 65535")
	}
	return nil
}
