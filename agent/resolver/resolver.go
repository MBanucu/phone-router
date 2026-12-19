package resolver

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"errors"
	"fmt"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/dnswire"
	"github.com/MBanucu/phone-router/agent/egressproxy"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const (
	// DefaultCacheTTL is how long a directory lookup is reused before refresh.
	DefaultCacheTTL = 30 * time.Second
	// DefaultQueryTimeout bounds one directory lookup triggered by DNS,
	// including up to DefaultLeaseAttempts endpoint probes, within common
	// 5 s DNS client timeouts.
	DefaultQueryTimeout = 5 * time.Second
	// DefaultForwardTimeout bounds one upstream DNS exchange.
	DefaultForwardTimeout = 2 * time.Second

	defaultRecordTTL = 30
)

// LookupFunc fetches the directory answer for one service name.
type LookupFunc func(ctx context.Context, service string) (resolve.Lookup, error)

// Options tune the resolver server and expose observability callbacks.
type Options struct {
	CacheTTL       time.Duration
	QueryTimeout   time.Duration
	ForwardTimeout time.Duration
	LeaseAttempts  int
	ProbeTimeout   time.Duration
	Now            func() time.Time
	LookupFunc     LookupFunc
	ProbeFunc      resolve.ProbeFunc
	DoHRootCAs     *x509.CertPool
	OnListening    func(address string)
	OnWarning      func(message string)
}

type cacheEntry struct {
	lookup    resolve.Lookup
	fetchedAt time.Time
}

type inflightLookup struct {
	done   chan struct{}
	lookup resolve.Lookup
	err    error
}

// Server answers local DNS queries and caches directory lookups by generation and expiry.
type Server struct {
	listen         string
	suffixLabels   []string
	upstream       string
	upstreamDoH    bool
	dohClient      *http.Client
	answerIP       net.IP
	answerType     dnswire.Type
	lookup         LookupFunc
	cacheTTL       time.Duration
	queryTimeout   time.Duration
	forwardTimeout time.Duration
	recordTTL      uint32
	now            func() time.Time
	onListening    func(string)
	onWarning      func(string)
	mu             sync.Mutex
	cache          map[string]cacheEntry
	calls          map[string]*inflightLookup
}

// New validates the config and prepares a resolver server using the directory lookup client.
func New(cfg config.Config, opts Options) (*Server, error) {
	if err := cfg.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent config: %w", err)
	}
	if err := cfg.Token.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent token: %w", err)
	}
	if cfg.Resolver == nil {
		return nil, errors.New("resolver config is required")
	}
	now := opts.Now
	if now == nil {
		now = time.Now
	}
	lookupFunc := opts.LookupFunc
	if lookupFunc == nil {
		client, err := resolve.NewClient(cfg.DirectoryURL, string(cfg.Token), resolve.DefaultTimeout)
		if err != nil {
			return nil, err
		}
		lookupFunc = client.LookupContext
	}
	var dialContext func(context.Context, string, string) (net.Conn, error)
	if cfg.EgressProxy != "" {
		egressDialer, err := egressproxy.NewDialer(cfg.EgressProxy, cfg.NoProxy, 0)
		if err != nil {
			return nil, fmt.Errorf("egress proxy: %w", err)
		}
		dialContext = egressDialer.DialContext
	}
	probe := opts.ProbeFunc
	if probe == nil {
		probe = resolve.NewProberWithDialer(nil, dialContext).ProbeEndpoint
	}
	upstreamDoH := strings.Contains(cfg.Resolver.Upstream, "://")
	var dohClient *http.Client
	if upstreamDoH {
		if dialContext == nil {
			dialer := &net.Dialer{}
			dialContext = dialer.DialContext
		}
		transport := &http.Transport{
			Proxy:             nil,
			DisableKeepAlives: true,
			MaxIdleConns:      1,
			DialContext:       dialContext,
			TLSClientConfig: &tls.Config{
				MinVersion: tls.VersionTLS12,
				RootCAs:    opts.DoHRootCAs,
			},
		}
		dohClient = &http.Client{Transport: transport}
	}
	leaseResolver, err := resolve.NewLeaseResolver(
		resolve.LeaseSourceFunc(lookupFunc),
		probe,
		resolve.LeaseResolverOptions{
			Attempts:     opts.LeaseAttempts,
			ProbeTimeout: opts.ProbeTimeout,
			Now:          now,
		})
	if err != nil {
		return nil, fmt.Errorf("lease resolver: %w", err)
	}
	cacheTTL, err := positiveDuration("cache TTL", opts.CacheTTL, DefaultCacheTTL)
	if err != nil {
		return nil, err
	}
	queryTimeout, err := positiveDuration("query timeout", opts.QueryTimeout, DefaultQueryTimeout)
	if err != nil {
		return nil, err
	}
	forwardTimeout, err := positiveDuration("forward timeout", opts.ForwardTimeout, DefaultForwardTimeout)
	if err != nil {
		return nil, err
	}
	answerIP, answerType, err := resolverAnswer(cfg.Resolver.Answer)
	if err != nil {
		return nil, err
	}
	return &Server{
		listen:         cfg.Resolver.Listen,
		suffixLabels:   strings.Split(strings.ToLower(cfg.Resolver.Suffix), "."),
		upstream:       cfg.Resolver.Upstream,
		upstreamDoH:    upstreamDoH,
		dohClient:      dohClient,
		answerIP:       answerIP,
		answerType:     answerType,
		lookup:         leaseResolver.LookupContext,
		cacheTTL:       cacheTTL,
		queryTimeout:   queryTimeout,
		forwardTimeout: forwardTimeout,
		recordTTL:      defaultRecordTTL,
		now:            now,
		onListening:    opts.OnListening,
		onWarning:      opts.OnWarning,
		cache:          make(map[string]cacheEntry),
		calls:          make(map[string]*inflightLookup),
	}, nil
}

func positiveDuration(field string, value, fallback time.Duration) (time.Duration, error) {
	if value == 0 {
		return fallback, nil
	}
	if value < 0 {
		return 0, fmt.Errorf("%s must be positive", field)
	}
	return value, nil
}

func resolverAnswer(raw string) (net.IP, dnswire.Type, error) {
	ip := net.ParseIP(raw)
	if ip == nil {
		return nil, 0, fmt.Errorf("resolver answer must be an IP address: %q", raw)
	}
	if ipv4 := ip.To4(); ipv4 != nil {
		return append(net.IP(nil), ipv4...), dnswire.TypeA, nil
	}
	return append(net.IP(nil), ip.To16()...), dnswire.TypeAAAA, nil
}

// Resolve returns the cached or fresh directory lookup for a service name.
func (s *Server) Resolve(ctx context.Context, service string) (resolve.Lookup, error) {
	if ctx == nil {
		return resolve.Lookup{}, errors.New("context must not be nil")
	}
	if err := config.ValidateServiceName(service); err != nil {
		return resolve.Lookup{}, fmt.Errorf("invalid service: %w", err)
	}
	now := s.now()
	cached := s.cachedLookup(service, now)
	if cached.present && cached.fresh {
		return cached.lookup, nil
	}
	lookup, err := s.loadLookup(ctx, service)
	if err != nil {
		return s.lookupFailure(service, cached, err)
	}
	now = s.now()
	if err := lookup.Validate(service); err != nil {
		return resolve.Lookup{}, fmt.Errorf("invalid directory lookup: %w", err)
	}
	if lookup.ExpiresAt <= now.UnixMilli() {
		return resolve.Lookup{}, fmt.Errorf("%w: lookup expired", resolve.ErrNotFound)
	}
	return s.acceptLookup(service, lookup, now)
}

type cachedLookupState struct {
	lookup  resolve.Lookup
	present bool
	fresh   bool
}

func (s *Server) cachedLookup(service string, now time.Time) cachedLookupState {
	s.mu.Lock()
	defer s.mu.Unlock()
	entry, found := s.cache[service]
	if !found {
		return cachedLookupState{}
	}
	unexpired := entry.lookup.ExpiresAt > now.UnixMilli()
	return cachedLookupState{
		lookup:  cloneLookup(entry.lookup),
		present: true,
		fresh:   unexpired && now.Before(entry.fetchedAt.Add(s.cacheTTL)),
	}
}

func (s *Server) lookupFailure(
	service string,
	cached cachedLookupState,
	err error) (resolve.Lookup, error) {
	if errors.Is(err, resolve.ErrNotFound) {
		s.forget(service)
		return resolve.Lookup{}, err
	}
	unexpired := cached.present && cached.lookup.ExpiresAt > s.now().UnixMilli()
	probeFailed := errors.Is(err, resolve.ErrProbeFailed)
	if (errors.Is(err, resolve.ErrUnreachable) || probeFailed) && unexpired {
		s.warn(fmt.Sprintf(
			"lookup failed for %s; serving cached generation %d until expiry: %v",
			service,
			cached.lookup.Generation,
			err))
		return cloneLookup(cached.lookup), nil
	}
	return resolve.Lookup{}, err
}

func (s *Server) acceptLookup(
	service string,
	lookup resolve.Lookup,
	now time.Time) (resolve.Lookup, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	existing, found := s.cache[service]
	if found && lookup.Generation < existing.lookup.Generation {
		if existing.lookup.ExpiresAt > now.UnixMilli() {
			existing.fetchedAt = now
			s.cache[service] = existing
			return cloneLookup(existing.lookup), nil
		}
		return resolve.Lookup{}, fmt.Errorf(
			"stale lookup generation %d for %s (current %d)",
			lookup.Generation,
			service,
			existing.lookup.Generation)
	}
	s.cache[service] = cacheEntry{lookup: cloneLookup(lookup), fetchedAt: now}
	return cloneLookup(lookup), nil
}

func (s *Server) forget(service string) {
	s.mu.Lock()
	delete(s.cache, service)
	s.mu.Unlock()
}

func (s *Server) loadLookup(ctx context.Context, service string) (resolve.Lookup, error) {
	s.mu.Lock()
	if call, found := s.calls[service]; found {
		s.mu.Unlock()
		select {
		case <-call.done:
			return cloneLookup(call.lookup), call.err
		case <-ctx.Done():
			return resolve.Lookup{}, ctx.Err()
		}
	}
	call := &inflightLookup{done: make(chan struct{})}
	s.calls[service] = call
	s.mu.Unlock()
	var lookup resolve.Lookup
	var err error
	func() {
		defer func() {
			if recovered := recover(); recovered != nil {
				err = fmt.Errorf("directory lookup panic: %v", recovered)
			}
			call.lookup = lookup
			call.err = err
			s.mu.Lock()
			delete(s.calls, service)
			s.mu.Unlock()
			close(call.done)
		}()
		lookup, err = s.fetchLookup(ctx, service)
	}()
	return cloneLookup(lookup), err
}

func (s *Server) fetchLookup(ctx context.Context, service string) (resolve.Lookup, error) {
	lookupCtx, cancel := context.WithTimeout(ctx, s.queryTimeout)
	defer cancel()
	lookup, err := s.lookup(lookupCtx, service)
	if err != nil {
		return resolve.Lookup{}, err
	}
	return lookup, nil
}

func (s *Server) warn(message string) {
	if s.onWarning != nil {
		s.onWarning(message)
	}
}

func cloneLookup(lookup resolve.Lookup) resolve.Lookup {
	cloned := lookup
	if lookup.Candidates == nil {
		cloned.Candidates = nil
		return cloned
	}
	cloned.Candidates = append(make([]resolve.Candidate, 0, len(lookup.Candidates)), lookup.Candidates...)
	return cloned
}
