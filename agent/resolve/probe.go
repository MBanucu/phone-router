package resolve

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	// DefaultPerCandidateTimeout bounds one candidate probe.
	DefaultPerCandidateTimeout = 500 * time.Millisecond
	// DefaultOverallDeadline bounds all candidate probes for one lookup.
	DefaultOverallDeadline = 2 * time.Second
	// DefaultNegativeCacheTTL is how long a failed probe is reused.
	DefaultNegativeCacheTTL = 30 * time.Second
	// DefaultPositiveCacheTTL is how long a successful probe is reused.
	DefaultPositiveCacheTTL = 5 * time.Second

	ProbeOutcomeOK           = "ok"
	ProbeOutcomeFailed       = "failed"
	ProbeOutcomeCachedOK     = "cached-ok"
	ProbeOutcomeCachedFailed = "cached-failed"

	maxProbeDetailBytes = 160
	maxProbeCacheItems  = 256
)

// ProbeResult is the outcome of checking one directory-returned candidate.
type ProbeResult struct {
	Kind           string `json:"kind"`
	Address        string `json:"address"`
	Outcome        string `json:"outcome"`
	Detail         string `json:"detail,omitempty"`
	DurationMillis int64  `json:"durationMillis"`
}

// ProbeReport is the best-first probe outcome for one lookup.
type ProbeReport struct {
	Service    string        `json:"service"`
	Generation int64         `json:"generation"`
	Chosen     *Candidate    `json:"chosen"`
	Probes     []ProbeResult `json:"probes"`
}

type probeSettings struct {
	perCandidateTimeout time.Duration
	overallDeadline     time.Duration
	negativeCacheTTL    time.Duration
	positiveCacheTTL    time.Duration
}

type probeCacheKey struct {
	service    string
	kind       string
	address    string
	generation int64
}

type probeCacheEntry struct {
	ok        bool
	expiresAt time.Time
}

// Prober checks directory-returned candidates best-first with bounded timeouts
// and a short in-memory negative/positive cache.
type Prober struct {
	settings    probeSettings
	clock       func() time.Time
	dialContext func(ctx context.Context, network, address string) (net.Conn, error)
	client      *http.Client
	mutex       sync.Mutex
	cache       map[probeCacheKey]probeCacheEntry
}

// NewProber builds a prober with bounded default timeouts and cache TTLs.
func NewProber() *Prober {
	prober := &Prober{
		settings: probeSettings{
			perCandidateTimeout: DefaultPerCandidateTimeout,
			overallDeadline:     DefaultOverallDeadline,
			negativeCacheTTL:    DefaultNegativeCacheTTL,
			positiveCacheTTL:    DefaultPositiveCacheTTL,
		},
		clock: time.Now,
		cache: make(map[probeCacheKey]probeCacheEntry),
	}
	dialer := &net.Dialer{}
	prober.dialContext = dialer.DialContext
	prober.client = &http.Client{
		Transport: &http.Transport{
			// Candidate probes must not inherit proxy environment settings or reuse sockets.
			Proxy:             nil,
			DisableKeepAlives: true,
			DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
				return prober.dialContext(ctx, network, address)
			},
		},
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
	return prober
}

// Probe walks the candidates in the exact directory-returned rank order and
// stops at the first reachable one. It only touches lookup.Candidates, never
// endpoint or fallback fields.
func (p *Prober) Probe(lookup Lookup) ProbeReport {
	report := ProbeReport{
		Service:    lookup.Service,
		Generation: lookup.Generation,
		Probes:     []ProbeResult{},
	}
	deadline := time.Now().Add(p.settings.overallDeadline)
	for _, candidate := range lookup.Candidates {
		now := p.clock()
		if candidate.ExpiresAt <= 0 || candidate.ExpiresAt <= now.UnixMilli() {
			report.Probes = append(report.Probes, failedProbe(candidate, "candidate expired", 0))
			continue
		}
		if outcome, cached := p.cachedOutcome(lookup, candidate, now); cached {
			report.Probes = append(report.Probes, ProbeResult{
				Kind:    candidate.Kind,
				Address: candidate.Address,
				Outcome: outcome,
			})
			if outcome == ProbeOutcomeCachedOK {
				chosen := candidate
				report.Chosen = &chosen
				break
			}
			continue
		}
		timeout := p.nextProbeTimeout(deadline)
		if timeout <= 0 {
			report.Probes = append(report.Probes, failedProbe(candidate, "overall deadline exceeded", 0))
			break
		}
		probeContext, cancel := context.WithTimeout(context.Background(), timeout)
		startedAt := time.Now()
		ok, detail := p.probeCandidate(probeContext, candidate)
		cancel()
		elapsed := time.Since(startedAt).Milliseconds()
		result := ProbeResult{
			Kind:           candidate.Kind,
			Address:        candidate.Address,
			Outcome:        ProbeOutcomeOK,
			Detail:         detail,
			DurationMillis: elapsed,
		}
		if !ok {
			result.Outcome = ProbeOutcomeFailed
		}
		p.storeOutcome(lookup, candidate, ok, now)
		report.Probes = append(report.Probes, result)
		if ok {
			chosen := candidate
			report.Chosen = &chosen
			break
		}
	}
	return report
}

func (p *Prober) nextProbeTimeout(deadline time.Time) time.Duration {
	remaining := time.Until(deadline)
	if remaining <= 0 {
		return 0
	}
	if remaining < p.settings.perCandidateTimeout {
		return remaining
	}
	return p.settings.perCandidateTimeout
}

func failedProbe(candidate Candidate, detail string, elapsed int64) ProbeResult {
	return ProbeResult{
		Kind:           candidate.Kind,
		Address:        candidate.Address,
		Outcome:        ProbeOutcomeFailed,
		Detail:         detail,
		DurationMillis: elapsed,
	}
}

func (p *Prober) probeCandidate(ctx context.Context, candidate Candidate) (bool, string) {
	switch candidate.Kind {
	case "loopback", "hotspot", "lan", "usb", "overlay":
		return p.probeTCP(ctx, candidate.Address)
	case "tunnel", "proxy-fallback":
		return p.probeHTTPHead(ctx, candidate.Address)
	default:
		return false, "unsupported candidate kind"
	}
}

func (p *Prober) probeTCP(ctx context.Context, address string) (bool, string) {
	target, err := tcpTarget(address)
	if err != nil {
		return false, err.Error()
	}
	connection, err := p.dialContext(ctx, "tcp", target)
	if err != nil {
		return false, probeFailureDetail(err)
	}
	connection.Close()
	return true, ""
}

func (p *Prober) probeHTTPHead(ctx context.Context, address string) (bool, string) {
	parsed, err := parseProbeURL(address)
	if err != nil {
		return false, err.Error()
	}
	request, err := http.NewRequestWithContext(ctx, http.MethodHead, parsed.String(), nil)
	if err != nil {
		return false, "build candidate probe request"
	}
	request.Header.Set("User-Agent", "phone-router-agent-probe")
	response, err := p.client.Do(request)
	if err != nil {
		return false, probeFailureDetail(err)
	}
	io.Copy(io.Discard, io.LimitReader(response.Body, 4096))
	response.Body.Close()
	detail := fmt.Sprintf("HTTP %d", response.StatusCode)
	if response.StatusCode >= http.StatusInternalServerError {
		return false, detail
	}
	return true, detail
}

func tcpTarget(address string) (string, error) {
	if strings.Contains(address, "://") {
		parsed, err := parseProbeURL(address)
		if err != nil {
			return "", err
		}
		host := parsed.Hostname()
		port := parsed.Port()
		if port == "" {
			if strings.EqualFold(parsed.Scheme, "https") {
				port = "443"
			} else {
				port = "80"
			}
		}
		if err := validatePort(port); err != nil {
			return "", err
		}
		return net.JoinHostPort(host, port), nil
	}
	if strings.ContainsAny(address, " \t\r\n/?#@") {
		return "", errors.New("invalid candidate host:port address")
	}
	host, port, err := net.SplitHostPort(address)
	if err != nil || host == "" {
		return "", errors.New("invalid candidate host:port address")
	}
	if err := validatePort(port); err != nil {
		return "", err
	}
	return net.JoinHostPort(host, port), nil
}

func parseProbeURL(address string) (*url.URL, error) {
	if strings.ContainsAny(address, " \t\r\n") {
		return nil, errors.New("invalid candidate URL")
	}
	parsed, err := url.Parse(address)
	if err != nil {
		return nil, errors.New("invalid candidate URL")
	}
	scheme := strings.ToLower(parsed.Scheme)
	if scheme != "http" && scheme != "https" {
		return nil, errors.New("candidate URL must be http or https")
	}
	if parsed.Host == "" || parsed.Hostname() == "" {
		return nil, errors.New("candidate URL is missing host")
	}
	if parsed.User != nil {
		return nil, errors.New("candidate URL must not include credentials")
	}
	if port := parsed.Port(); port != "" {
		if err := validatePort(port); err != nil {
			return nil, err
		}
	}
	parsed.Scheme = scheme
	return parsed, nil
}

func validatePort(port string) error {
	number, err := strconv.Atoi(port)
	if err != nil || number < 1 || number > 65535 {
		return errors.New("candidate address has invalid port")
	}
	return nil
}

func probeFailureDetail(err error) string {
	if errors.Is(err, context.DeadlineExceeded) {
		return "timeout"
	}
	var netError net.Error
	if errors.As(err, &netError) && netError.Timeout() {
		return "timeout"
	}
	var opError *net.OpError
	if errors.As(err, &opError) && opError.Err != nil {
		return boundedDetail(opError.Err.Error())
	}
	return boundedDetail(err.Error())
}

func boundedDetail(text string) string {
	var builder strings.Builder
	for _, character := range text {
		if character < 0x20 || character == 0x7f {
			character = ' '
		}
		builder.WriteRune(character)
		if builder.Len() >= maxProbeDetailBytes {
			break
		}
	}
	return strings.TrimSpace(builder.String())
}

func probeKey(lookup Lookup, candidate Candidate) probeCacheKey {
	return probeCacheKey{
		service:    lookup.Service,
		kind:       candidate.Kind,
		address:    candidate.Address,
		generation: lookup.Generation,
	}
}

func (p *Prober) cachedOutcome(lookup Lookup, candidate Candidate, now time.Time) (string, bool) {
	key := probeKey(lookup, candidate)
	p.mutex.Lock()
	entry, found := p.cache[key]
	if found && !now.Before(entry.expiresAt) {
		delete(p.cache, key)
		found = false
	}
	p.mutex.Unlock()
	if !found {
		return "", false
	}
	if entry.ok {
		return ProbeOutcomeCachedOK, true
	}
	return ProbeOutcomeCachedFailed, true
}

func (p *Prober) storeOutcome(lookup Lookup, candidate Candidate, ok bool, now time.Time) {
	ttl := p.settings.negativeCacheTTL
	if ok {
		ttl = p.settings.positiveCacheTTL
	}
	if ttl <= 0 {
		return
	}
	expiresAt := now.Add(ttl)
	candidateExpiry := time.UnixMilli(candidate.ExpiresAt)
	if candidateExpiry.Before(expiresAt) {
		expiresAt = candidateExpiry
	}
	if !expiresAt.After(now) {
		return
	}
	key := probeKey(lookup, candidate)
	p.mutex.Lock()
	defer p.mutex.Unlock()
	for existingKey, entry := range p.cache {
		if !now.Before(entry.expiresAt) {
			delete(p.cache, existingKey)
		}
	}
	if _, exists := p.cache[key]; !exists && len(p.cache) >= maxProbeCacheItems {
		for existingKey := range p.cache {
			delete(p.cache, existingKey)
			break
		}
	}
	p.cache[key] = probeCacheEntry{ok: ok, expiresAt: expiresAt}
}
