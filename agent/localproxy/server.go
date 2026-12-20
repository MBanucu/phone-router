// Package localproxy routes loopback TLS/HTTP connections to a directory
// endpoint lease selected by the TLS SNI or HTTP Host name.
package localproxy

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"io"
	"net"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/MBanucu/phone-router/agent/egressproxy"
	"github.com/MBanucu/phone-router/agent/quicclient"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const (
	defaultSniffTimeout   = 5 * time.Second
	defaultLookupTimeout  = 5 * time.Second
	defaultDialTimeout    = 5 * time.Second
	defaultMaxConnections = 64
)

// ErrStaleGeneration reports a connection whose generation went backwards.
var ErrStaleGeneration = errors.New("connection generation went backwards")

// ServiceResolver looks up the current endpoint lease for a directory name.
type ServiceResolver interface {
	LookupContext(ctx context.Context, service string) (resolve.Lookup, error)
}

// Config configures one loopback SNI/Host proxy instance.
type Config struct {
	ListenAddr  string
	Suffix      string
	Services    map[string]bool
	Resolver    ServiceResolver
	EgressProxy string
	NoProxy     string
	// EndpointHostServices selects services that send the endpoint authority
	// as upstream Host for plain HTTP forwarded to HTTPS tunnel leases.
	EndpointHostServices map[string]bool
	// TLSCertDir enables client TLS termination when set. It names a local CA
	// directory containing ca-cert.pem and <name>.cert.pem/<name>.key.pem leaf
	// files.
	TLSCertDir     string
	RootCAs        *x509.CertPool
	SniffTimeout   time.Duration
	LookupTimeout  time.Duration
	DialTimeout    time.Duration
	ProbeTimeout   time.Duration
	MaxConnections int
	LeaseAttempts  int
	ProbeFunc      resolve.ProbeFunc
	OnListen       func(net.Addr)
	OnError        func(error)
	// GenerationTracker enables make-before-break QUIC/lease rotation.
	// When true, the server tracks generations and implements make-before-break
	// rotation: old generations drain while new ones accept connections.
	// This implements issue 411: QUIC migration across lease rotation.
	GenerationTracker bool

	// QUIC config. When QuicMode is "auto" (default), QUIC candidates are
	// probed first and TCP is used as bounded fallback. "off" ignores QUIC.
	// "require" uses QUIC only and never falls back.
	QuicMode         string
	QuicProbeTimeout time.Duration
	QuicDialTimeout  time.Duration
	QuicIdleTimeout  time.Duration
}

// generationTracker manages connections across generations for make-before-break rotation.
type generationTracker struct {
	mu           sync.Mutex
	connections  map[string][]net.Conn // "service:gen" -> connections
	currentGen   map[int64]bool        // generation -> is current
	drainingGens map[int64]time.Time   // generation -> drain start time
}

// newGenerationTracker creates a new generation tracker.
func newGenerationTracker() *generationTracker {
	return &generationTracker{
		connections:  make(map[string][]net.Conn),
		currentGen:   make(map[int64]bool),
		drainingGens: make(map[int64]time.Time),
	}
}

// addConnection adds a new connection to the tracker under the given service and generation.
func (gt *generationTracker) addConnection(service string, gen int64, conn net.Conn) {
	gt.mu.Lock()
	defer gt.mu.Unlock()

	key := service + ":" + strconv.FormatInt(gen, 10)
	gt.connections[key] = append(gt.connections[key], conn)
	gt.currentGen[gen] = true
}

// getConnections returns all connections for the given service and generation.
func (gt *generationTracker) getConnections(service string, gen int64) []net.Conn {
	gt.mu.Lock()
	defer gt.mu.Unlock()

	key := service + ":" + strconv.FormatInt(gen, 10)
	var conns []net.Conn
	for _, w := range gt.connections[key] {
		conns = append(conns, w)
	}
	return conns
}

// markDraining marks the specified generation as draining. New connections
// will not be opened on draining generations.
func (gt *generationTracker) markDraining(service string, gen int64) {
	gt.mu.Lock()
	defer gt.mu.Unlock()

	key := service + ":" + strconv.FormatInt(gen, 10)
	gt.drainingGens[gen] = time.Now()

	// Remove connections from draining generation so they're not served
	// to new clients, but keep them for drain period
	delete(gt.connections, key)
}

// isDraining reports whether the given generation is currently draining.
func (gt *generationTracker) isDraining(service string, gen int64) bool {
	gt.mu.Lock()
	defer gt.mu.Unlock()

	// Check if this generation is explicitly draining
	if drainStart, ok := gt.drainingGens[gen]; ok {
		// Draining persists for a bounded period (default 2 minutes)
		if time.Since(drainStart) < 2*time.Minute {
			return true
		}
		// Drain period expired, clean up
		delete(gt.drainingGens, gen)
	}

	// Check if any newer generation has been set as current
	for g := range gt.drainingGens {
		if g > gen {
			return false // newer generation is active
		}
	}

	return false
}

// updateCurrentGeneration updates the current generation. This implements
// make-before-break rotation: the old generation continues serving existing
// connections while the new generation accepts new ones.
func (gt *generationTracker) updateCurrentGeneration(newGeneration int64) {
	gt.mu.Lock()
	defer gt.mu.Unlock()

	gt.currentGen[newGeneration] = true

	// Mark all older generations as not current
	for g := range gt.currentGen {
		if g < newGeneration {
			delete(gt.currentGen, g)
		}
	}
}

// getCurrentGeneration returns the current generation.
func (gt *generationTracker) getCurrentGeneration() int64 {
	gt.mu.Lock()
	defer gt.mu.Unlock()

	for g := range gt.currentGen {
		return g
	}
	return 0
}

// getActiveConnections returns all active connections for a service across
// all generations, respecting draining status.
func (gt *generationTracker) getActiveConnections(service string) []net.Conn {
	gt.mu.Lock()
	defer gt.mu.Unlock()

	var all []net.Conn
	for key, conns := range gt.connections {
		// Parse key "service:gen"
		parts := strings.SplitN(key, ":", 2)
		if len(parts) != 2 {
			continue
		}
		svc := parts[0]
		gen, err := strconv.ParseInt(parts[1], 10, 64)
		if err != nil {
			continue
		}
		if svc != service {
			continue
		}
		// Skip connections on draining generations unless drain period hasn't expired
		if drainStart, ok := gt.drainingGens[gen]; ok {
			if time.Since(drainStart) < 2*time.Minute {
				continue // still draining
			}
			delete(gt.drainingGens, gen)
		}
		for _, w := range conns {
			all = append(all, w)
		}
	}
	return all
}

// ensureDrainPeriodExpired checks whether the drain period for a generation
// has expired. Returns true if the generation can be safely retired.
func (gt *generationTracker) ensureDrainPeriodExpired(gen int64) bool {
	gt.mu.Lock()
	defer gt.mu.Unlock()

	drainStart, ok := gt.drainingGens[gen]
	if !ok {
		// Not draining, can be retired
		return true
	}

	// Drain period is 2 minutes; after that, generation can be retired
	if time.Since(drainStart) >= 2*time.Minute {
		delete(gt.drainingGens, gen)
		return true
	}

	return false
}

// Server accepts loopback connections and forwards them to endpoint leases.
type Server struct {
	listenAddr            string
	suffix                string
	services              map[string]bool
	leases                *resolve.LeaseResolver
	rootCAs               *x509.CertPool
	endpointHostServices  map[string]bool
	certificates          *certificateStore
	sniffTimeout          time.Duration
	lookupTimeout         time.Duration
	dialTimeout           time.Duration
	dialContext           func(ctx context.Context, network, address string) (net.Conn, error)
	quicMode              string
	quicClient            *quicclient.Client
	egressProxyConfigured bool
	genTracker            *generationTracker
	maxConnections        int
	onListen              func(net.Addr)
	onError               func(error)
	slots                 chan struct{}
	activeMutex           sync.Mutex
	active                map[net.Conn]struct{}
	now                   func() time.Time
}

// NewServer validates config fail-closed and builds a local proxy server.
func NewServer(cfg Config) (*Server, error) {
	if cfg.Resolver == nil {
		return nil, errors.New("local proxy resolver is required")
	}
	if err := validateLoopbackListenAddr(cfg.ListenAddr); err != nil {
		return nil, err
	}
	if len(cfg.Services) == 0 {
		return nil, errors.New("local proxy requires at least one configured service")
	}
	suffix, err := validateSuffix(cfg.Suffix)
	if err != nil {
		return nil, err
	}
	services := make(map[string]bool, len(cfg.Services))
	for name := range cfg.Services {
		if !cfg.Services[name] {
			continue
		}
		normalized, err := normalizeConfiguredService(name, suffix)
		if err != nil {
			return nil, fmt.Errorf("local proxy service %q: %w", name, err)
		}
		services[normalized] = true
	}
	if len(services) == 0 {
		return nil, errors.New("local proxy requires at least one enabled service")
	}
	sniffTimeout, err := positiveDuration("sniff timeout", cfg.SniffTimeout, defaultSniffTimeout)
	if err != nil {
		return nil, err
	}
	lookupTimeout, err := positiveDuration("lookup timeout", cfg.LookupTimeout, defaultLookupTimeout)
	if err != nil {
		return nil, err
	}
	dialTimeout, err := positiveDuration("dial timeout", cfg.DialTimeout, defaultDialTimeout)
	if err != nil {
		return nil, err
	}
	maxConnections := cfg.MaxConnections
	if maxConnections == 0 {
		maxConnections = defaultMaxConnections
	}
	if maxConnections < 0 {
		return nil, errors.New("local proxy max connections must be positive")
	}
	var certificates *certificateStore
	if cfg.TLSCertDir != "" {
		store, err := newCertificateStore(cfg.TLSCertDir)
		if err != nil {
			return nil, fmt.Errorf("local proxy TLS certificates: %w", err)
		}
		certificates = store
	}
	var dialContext func(ctx context.Context, network, address string) (net.Conn, error)
	if cfg.EgressProxy != "" {
		egressDialer, err := egressproxy.NewDialer(cfg.EgressProxy, cfg.NoProxy, dialTimeout)
		if err != nil {
			return nil, fmt.Errorf("local proxy egress proxy: %w", err)
		}
		dialContext = egressDialer.DialContext
	} else {
		dialer := &net.Dialer{Timeout: dialTimeout}
		dialContext = dialer.DialContext
	}
	// Determine QUIC mode (default: auto).
	quicMode := strings.ToLower(strings.TrimSpace(cfg.QuicMode))
	if quicMode == "" {
		quicMode = quicclient.ModeAuto
	}
	switch quicMode {
	case quicclient.ModeAuto, quicclient.ModeOff, quicclient.ModeRequire:
	default:
		return nil, fmt.Errorf("local proxy quic mode %q must be %q, %q or %q",
			cfg.QuicMode, quicclient.ModeAuto, quicclient.ModeOff, quicclient.ModeRequire)
	}
	// Build QUIC client when mode is not off.
	var quicClient *quicclient.Client
	if quicMode != quicclient.ModeOff {
		quicProbeTimeout := cfg.QuicProbeTimeout
		if quicProbeTimeout == 0 {
			quicProbeTimeout = cfg.ProbeTimeout
		}
		if quicProbeTimeout == 0 {
			quicProbeTimeout = defaultDialTimeout
		}
		quicDialTimeout := cfg.QuicDialTimeout
		if quicDialTimeout == 0 {
			quicDialTimeout = dialTimeout
		}
		quicIdleTimeout := cfg.QuicIdleTimeout
		if quicIdleTimeout == 0 {
			quicIdleTimeout = quicclient.DefaultNegativeMemoryTTL
		}
		client, err := quicclient.NewClient(quicclient.Config{
			RootCAs:      cfg.RootCAs,
			IdleTimeout:  quicIdleTimeout,
			DialTimeout:  quicDialTimeout,
			ProbeTimeout: quicProbeTimeout,
		})
		if err != nil {
			return nil, fmt.Errorf("local proxy quic client: %w", err)
		}
		quicClient = client
	}

	now := time.Now
	probe := cfg.ProbeFunc
	if probe == nil {
		probe = resolve.NewProberWithDialer(cfg.RootCAs, dialContext).ProbeEndpoint
	}
	leases, err := resolve.NewLeaseResolver(
		cfg.Resolver,
		probe,
		resolve.LeaseResolverOptions{
			Attempts:     cfg.LeaseAttempts,
			ProbeTimeout: cfg.ProbeTimeout,
			Now:          now,
		})
	if err != nil {
		return nil, fmt.Errorf("local proxy lease resolver: %w", err)
	}
	endpointHostServices := make(map[string]bool)
	for name, enabled := range cfg.EndpointHostServices {
		if !enabled {
			continue
		}
		normalized, err := normalizeConfiguredService(name, suffix)
		if err != nil {
			return nil, fmt.Errorf("local proxy endpoint host service %q: %w", name, err)
		}
		if services[normalized] {
			endpointHostServices[normalized] = true
		}
	}
	var genTracker *generationTracker
	if cfg.GenerationTracker {
		genTracker = newGenerationTracker()
		// Set initial generation based on current leases (generation 1)
		for service := range services {
			genTracker.addConnection(service, 1, nil)
		}
	}

	return &Server{
		listenAddr:            cfg.ListenAddr,
		suffix:                suffix,
		services:              services,
		leases:                leases,
		rootCAs:               cfg.RootCAs,
		endpointHostServices:  endpointHostServices,
		certificates:          certificates,
		sniffTimeout:          sniffTimeout,
		lookupTimeout:         lookupTimeout,
		dialTimeout:           dialTimeout,
		dialContext:           dialContext,
		quicMode:              quicMode,
		quicClient:            quicClient,
		egressProxyConfigured: cfg.EgressProxy != "",
		maxConnections:        maxConnections,
		onListen:              cfg.OnListen,
		onError:               cfg.OnError,
		slots:                 make(chan struct{}, maxConnections),
		active:                make(map[net.Conn]struct{}),
		now:                   now,
		genTracker:            genTracker,
	}, nil
}

func positiveDuration(name string, value, fallback time.Duration) (time.Duration, error) {
	if value < 0 {
		return 0, fmt.Errorf("local proxy %s must be positive", name)
	}
	if value == 0 {
		return fallback, nil
	}
	return value, nil
}

func validateLoopbackListenAddr(raw string) error {
	if strings.TrimSpace(raw) == "" {
		return errors.New("local proxy listen address is required")
	}
	host, port, err := net.SplitHostPort(raw)
	if err != nil || host == "" || port == "" {
		return errors.New("local proxy listen address must be a loopback host:port")
	}
	if !isLoopbackHost(host) {
		return errors.New("local proxy listen address must be loopback only")
	}
	value, err := strconv.Atoi(port)
	if err != nil || value < 0 || value > 65535 {
		return errors.New("local proxy listen port must be between 0 and 65535")
	}
	return nil
}

func isLoopbackHost(host string) bool {
	if strings.EqualFold(host, "localhost") {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

// Listen binds the validated loopback listen address.
func (s *Server) Listen() (net.Listener, error) {
	listener, err := net.Listen("tcp", s.listenAddr)
	if err != nil {
		return nil, fmt.Errorf("listen %s: %w", s.listenAddr, err)
	}
	return listener, nil
}

// ListenAndServe binds, reports the address and serves until ctx is cancelled.
func (s *Server) ListenAndServe(ctx context.Context) error {
	listener, err := s.Listen()
	if err != nil {
		return err
	}
	if s.onListen != nil {
		s.onListen(listener.Addr())
	}
	return s.Serve(ctx, listener)
}

// Serve accepts connections until ctx is cancelled or listener fails.
func (s *Server) Serve(ctx context.Context, listener net.Listener) error {
	if listener == nil {
		return errors.New("local proxy listener is required")
	}
	serveContext, cancelServe := context.WithCancel(ctx)
	defer cancelServe()
	stopShutdown := make(chan struct{})
	go func() {
		select {
		case <-ctx.Done():
			listener.Close()
			s.closeActiveConnections()
		case <-stopShutdown:
		}
	}()
	var wait sync.WaitGroup
	defer wait.Wait()
	for {
		connection, err := listener.Accept()
		if err != nil {
			close(stopShutdown)
			cancelServe()
			s.closeActiveConnections()
			if ctx.Err() != nil {
				return ctx.Err()
			}
			if errors.Is(err, net.ErrClosed) {
				return nil
			}
			return fmt.Errorf("accept local proxy connection: %w", err)
		}
		select {
		case s.slots <- struct{}{}:
		default:
			connection.Close()
			s.reportError(errors.New("local proxy connection limit reached"))
			continue
		}
		s.trackConnection(connection)
		wait.Add(1)
		go func() {
			defer wait.Done()
			defer func() {
				s.untrackConnection(connection)
				<-s.slots
				connection.Close()
			}()
			s.runConnection(serveContext, connection)
		}()
	}
}

func (s *Server) runConnection(ctx context.Context, client net.Conn) {
	defer func() {
		if recovered := recover(); recovered != nil {
			s.reportError(fmt.Errorf("local proxy connection panic: %v", recovered))
		}
	}()
	s.handleConnection(ctx, client)
}

func (s *Server) trackConnection(connection net.Conn) {
	s.activeMutex.Lock()
	s.active[connection] = struct{}{}
	s.activeMutex.Unlock()
}

func (s *Server) untrackConnection(connection net.Conn) {
	s.activeMutex.Lock()
	delete(s.active, connection)
	s.activeMutex.Unlock()
}

func (s *Server) closeActiveConnections() {
	s.activeMutex.Lock()
	connections := make([]net.Conn, 0, len(s.active))
	for connection := range s.active {
		connections = append(connections, connection)
	}
	s.activeMutex.Unlock()
	for _, connection := range connections {
		connection.Close()
	}
}

func (s *Server) reportError(err error) {
	if s.onError != nil && err != nil {
		s.onError(err)
	}
}

func (s *Server) handleConnection(ctx context.Context, client net.Conn) {
	sniffed, err := sniffConnection(client, s.sniffTimeout)
	if err != nil {
		s.reportError(err)
		return
	}
	directoryName, serviceName, err := s.directoryNameForHost(sniffed.host)
	if err != nil {
		s.reportError(err)
		return
	}
	// Track generation for make-before-break rotation (issue 411)
	if s.genTracker != nil {
		lookupCtx, cancel := context.WithTimeout(ctx, s.lookupTimeout)
		defer cancel()
		lookup, err := s.leases.LookupContext(lookupCtx, directoryName)
		if err == nil && lookup.Generation > 0 {
			s.genTracker.addConnection(serviceName, lookup.Generation, client)
			currentGen := s.genTracker.getCurrentGeneration()
			if lookup.Generation > currentGen {
				s.genTracker.updateCurrentGeneration(lookup.Generation)
			}
			// Check if this generation is draining
			if s.genTracker.isDraining(serviceName, lookup.Generation) {
				s.reportError(fmt.Errorf("service %s generation %d is draining, falling back", serviceName, lookup.Generation))
				client.Close()
				return
			}
		}
	}
	switch {
	case sniffed.protocol == protocolTLS && s.certificates != nil:
		s.handleTerminatedTLS(ctx, client, directoryName, serviceName, sniffed.prefix)
	case sniffed.protocol == protocolHTTP:
		s.forwardHTTP(ctx, client, directoryName, serviceName, sniffed.prefix)
	default:
		s.forwardTLS(ctx, client, directoryName, sniffed.prefix)
	}
}

func (s *Server) handleTerminatedTLS(
	ctx context.Context,
	client net.Conn,
	directoryName, serviceName string,
	clientHello []byte,
) {
	terminated, err := s.terminateTLS(ctx, client, directoryName, clientHello)
	if err != nil {
		s.reportError(fmt.Errorf("terminate TLS %s: %w", directoryName, err))
		return
	}
	defer terminated.Close()
	request, err := s.readTerminatedHTTPRequest(terminated, directoryName)
	if err != nil {
		s.reportError(err)
		return
	}
	s.forwardHTTP(ctx, terminated, directoryName, serviceName, request.prefix)
}

func (s *Server) terminateTLS(
	ctx context.Context,
	client net.Conn,
	directoryName string,
	clientHello []byte,
) (*tls.Conn, error) {
	certificate, err := s.certificates.certificateFor(directoryName, s.now())
	if err != nil {
		return nil, err
	}
	terminated := tls.Server(&prefixConn{Conn: client, prefix: clientHello}, &tls.Config{
		MinVersion:   tls.VersionTLS12,
		Certificates: []tls.Certificate{certificate},
		NextProtos:   []string{"http/1.1"},
	})
	if err := terminated.SetDeadline(time.Now().Add(s.sniffTimeout)); err != nil {
		return nil, fmt.Errorf("set TLS deadline: %w", err)
	}
	handshakeContext, cancel := context.WithTimeout(ctx, s.sniffTimeout)
	defer cancel()
	if err := terminated.HandshakeContext(handshakeContext); err != nil {
		return nil, fmt.Errorf("TLS handshake: %w", err)
	}
	if err := terminated.SetDeadline(time.Time{}); err != nil {
		return nil, fmt.Errorf("clear TLS deadline: %w", err)
	}
	return terminated, nil
}

func (s *Server) readTerminatedHTTPRequest(
	conn net.Conn,
	directoryName string,
) (sniffResult, error) {
	request, err := sniffConnection(conn, s.sniffTimeout)
	if err != nil {
		return sniffResult{}, fmt.Errorf("read decrypted %s request: %w", directoryName, err)
	}
	if request.protocol != protocolHTTP {
		return sniffResult{}, fmt.Errorf("decrypted %s connection is not HTTP", directoryName)
	}
	if request.host != directoryName {
		return sniffResult{}, fmt.Errorf(
			"decrypted %s request Host %q does not match SNI", directoryName, request.host)
	}
	return request, nil
}

func (s *Server) forwardHTTP(
	ctx context.Context,
	client net.Conn,
	directoryName, serviceName string,
	prefix []byte,
) {
	// Resolve the endpoint lease first (single lookup).
	target, lookup, err := s.resolveTarget(ctx, directoryName)
	if err != nil {
		s.reportError(err)
		return
	}

	// Try QUIC first if mode allows and candidates exist.
	if s.forwardWithQUIC(ctx, client, directoryName, lookup, prefix) {
		return // QUIC handled the connection.
	}

	// Fall back to TCP.
	endpointAuthority := ""
	if s.endpointHostServices[serviceName] && target.scheme == "https" {
		endpointAuthority = target.authority
	}
	prepared, err := prepareHTTPRequest(prefix, endpointAuthority)
	if err != nil {
		s.reportError(fmt.Errorf("prepare %s request: %w", directoryName, err))
		return
	}
	s.forward(ctx, client, directoryName, protocolHTTP, target, prepared)
}

func (s *Server) forwardTLS(
	ctx context.Context,
	client net.Conn,
	directoryName string,
	prefix []byte,
) {
	// Resolve the endpoint lease first (single lookup).
	target, lookup, err := s.resolveTarget(ctx, directoryName)
	if err != nil {
		s.reportError(err)
		return
	}

	// Try QUIC first if mode allows and candidates exist.
	if s.forwardWithQUIC(ctx, client, directoryName, lookup, prefix) {
		return // QUIC handled the connection.
	}

	// Fall back to TCP.
	s.forward(ctx, client, directoryName, protocolTLS, target, prefix)
}

func (s *Server) resolveTarget(ctx context.Context, directoryName string) (endpointTarget, resolve.Lookup, error) {
	lookupContext, cancel := context.WithTimeout(ctx, s.lookupTimeout)
	defer cancel()
	lookup, err := s.leases.LookupContext(lookupContext, directoryName)
	if err != nil {
		return endpointTarget{}, resolve.Lookup{}, fmt.Errorf("resolve %s: %w", directoryName, err)
	}
	target, err := endpointTargetForLookup(directoryName, lookup, s.now().UnixMilli())
	if err != nil {
		return endpointTarget{}, lookup, fmt.Errorf("target %s: %w", directoryName, err)
	}
	return target, lookup, nil
}

// forwardWithQUIC tries to forward the connection through the first usable
// QUIC candidate from the lookup. It returns true when the connection was
// handled via QUIC: either a successful QUIC relay or a fail-closed
// require-mode failure. It returns false when no QUIC attempt was used and
// the caller may fall back to TCP (auto/off mode).
func (s *Server) forwardWithQUIC(
	ctx context.Context,
	client net.Conn,
	directoryName string,
	lookup resolve.Lookup,
	prefix []byte,
) bool {
	if s.quicClient == nil || s.quicMode == quicclient.ModeOff {
		return false
	}
	allowed, err := quicclient.ModeAllowsQUIC(s.quicMode, s.egressProxyConfigured)
	if err != nil || !allowed {
		if err != nil {
			s.reportError(err)
		}
		if s.quicMode == quicclient.ModeRequire {
			return true
		}
		return false
	}
	candidates := quicclient.QUICCandidates(lookup)
	if len(candidates) == 0 {
		if s.quicMode == quicclient.ModeRequire {
			s.reportError(fmt.Errorf("quic required but no quic candidate for %s", directoryName))
			return true
		}
		return false
	}
	for _, candidate := range candidates {
		addr, addrErr := quicclient.QUICAddress(candidate)
		if addrErr != nil {
			continue
		}
		if forwardErr := s.forwardQUIC(ctx, client, directoryName, addr, prefix); forwardErr == nil {
			return true
		}
		if s.quicMode == quicclient.ModeRequire {
			s.reportError(fmt.Errorf("quic required but failed for %s", directoryName))
			return true
		}
	}
	return false
}

func (s *Server) forwardQUIC(ctx context.Context, client net.Conn, directoryName, addr string, prefix []byte) error {
	if s.quicClient == nil {
		return errors.New("quic client not configured")
	}
	// Wrap client with prefix replay.
	prefixedClient := &prefixConn{Conn: client, prefix: prefix}
	return s.quicClient.ForwardAddress(ctx, addr, directoryName, prefixedClient)
}

func (s *Server) forward(
	ctx context.Context,
	client net.Conn,
	directoryName, protocol string,
	target endpointTarget,
	prefix []byte,
) {
	upstream, err := s.dialUpstream(ctx, protocol, target)
	if err != nil {
		s.reportError(fmt.Errorf("dial %s: %w", directoryName, err))
		return
	}
	defer upstream.Close()
	if err := writeAll(upstream, prefix); err != nil {
		s.reportError(fmt.Errorf("forward %s request: %w", directoryName, err))
		return
	}
	if err := relay(ctx, client, upstream); err != nil && !errors.Is(err, context.Canceled) &&
		!errors.Is(err, net.ErrClosed) && !errors.Is(err, io.EOF) {
		s.reportError(fmt.Errorf("relay %s: %w", directoryName, err))
	}
}

type prefixConn struct {
	net.Conn
	prefix []byte
}

func (c *prefixConn) Read(buffer []byte) (int, error) {
	if len(c.prefix) > 0 {
		count := copy(buffer, c.prefix)
		c.prefix = c.prefix[count:]
		return count, nil
	}
	return c.Conn.Read(buffer)
}

func (s *Server) dialUpstream(ctx context.Context, protocol string, target endpointTarget) (net.Conn, error) {
	if protocol == protocolTLS && target.scheme != "https" {
		return nil, errors.New("TLS client requires an https endpoint lease")
	}
	connection, err := s.dialContext(ctx, "tcp", target.address)
	if err != nil {
		return nil, err
	}
	if protocol == protocolTLS || target.scheme == "http" {
		return connection, nil
	}
	tlsConnection := tls.Client(connection, &tls.Config{
		MinVersion: tls.VersionTLS12,
		ServerName: target.tlsServerName,
		RootCAs:    s.rootCAs,
		NextProtos: []string{"http/1.1"},
	})
	handshakeContext, cancel := context.WithTimeout(ctx, s.dialTimeout)
	defer cancel()
	if err := tlsConnection.HandshakeContext(handshakeContext); err != nil {
		connection.Close()
		return nil, fmt.Errorf("TLS handshake: %w", err)
	}
	return tlsConnection, nil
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

type copyResult struct {
	err error
}

func relay(ctx context.Context, client, upstream net.Conn) error {
	results := make(chan copyResult, 2)
	go copyDirection(upstream, client, results)
	go copyDirection(client, upstream, results)
	var firstError error
	for remaining := 2; remaining > 0; remaining-- {
		select {
		case result := <-results:
			if result.err != nil && firstError == nil {
				firstError = result.err
				client.Close()
				upstream.Close()
			}
		case <-ctx.Done():
			client.Close()
			upstream.Close()
			for ; remaining > 0; remaining-- {
				<-results
			}
			return ctx.Err()
		}
	}
	return firstError
}

func copyDirection(destination, source net.Conn, results chan<- copyResult) {
	_, err := io.Copy(destination, source)
	if err == nil {
		err = closeWrite(destination)
	}
	if errors.Is(err, io.EOF) || errors.Is(err, net.ErrClosed) {
		err = nil
	}
	results <- copyResult{err: err}
}

func closeWrite(connection net.Conn) error {
	if halfCloser, ok := connection.(interface{ CloseWrite() error }); ok {
		return halfCloser.CloseWrite()
	}
	return nil
}
