package registrar

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"mime"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

const (
	maxRequestBodyBytes = 4096
	maxRetryAfter       = 30
	authFailureBudget   = 4
)

type registration struct {
	name       string
	origin     string
	generation int64
	expiresAt  time.Time
}

type nameLock struct {
	mu   sync.Mutex
	refs int
}

// Server runs the registrar DNS interceptor and HTTP API for one publisher.
type Server struct {
	hostname      string
	dnsListen     string
	apiListen     string
	apiKey        config.Token
	declarer      Declarer
	clock         func() time.Time
	leaseDuration time.Duration
	leaseSeconds  int64
	sweepInterval time.Duration
	onError       func(error)

	mu          sync.Mutex
	active      map[string]*registration
	generations map[string]int64
	nameLocks   map[string]*nameLock

	authMu           sync.Mutex
	authFailures     int
	authBlockedUntil time.Time

	startMu   sync.Mutex
	started   bool
	closed    atomic.Bool
	closeOnce sync.Once

	udpConn     net.PacketConn
	tcpListener net.Listener
	apiListener net.Listener
	httpServer  *http.Server
	cancel      context.CancelFunc
	stopCh      chan struct{}
	wg          sync.WaitGroup
	connMu      sync.Mutex
	tcpConns    map[net.Conn]struct{}
	tcpSlots    chan struct{}
}

// New validates cfg and prepares the servers without binding listeners.
func New(cfg Config, declarer Declarer, opts Options) (*Server, error) {
	if declarer == nil {
		return nil, errors.New("declarer must not be nil")
	}
	validated, err := validateConfig(cfg)
	if err != nil {
		return nil, err
	}
	clock := opts.Clock
	if clock == nil {
		clock = time.Now
	}
	leaseDuration := opts.LeaseDuration
	if leaseDuration == 0 {
		leaseDuration = DefaultLeaseDuration
	}
	leaseSeconds, err := positiveLeaseSeconds(leaseDuration)
	if err != nil {
		return nil, err
	}
	sweepInterval := opts.SweepInterval
	if sweepInterval == 0 {
		sweepInterval = defaultSweepInterval
	}
	if sweepInterval < 0 {
		return nil, errors.New("sweep interval must not be negative")
	}
	onError := opts.OnError
	if onError == nil {
		onError = func(error) {}
	}
	return &Server{
		hostname:      validated.Hostname,
		dnsListen:     validated.DNSListen,
		apiListen:     validated.APIListen,
		apiKey:        validated.APIKey,
		declarer:      declarer,
		clock:         clock,
		leaseDuration: leaseDuration,
		leaseSeconds:  leaseSeconds,
		sweepInterval: sweepInterval,
		onError:       onError,
		active:        make(map[string]*registration),
		generations:   make(map[string]int64),
		nameLocks:     make(map[string]*nameLock),
		stopCh:        make(chan struct{}),
		tcpConns:      make(map[net.Conn]struct{}),
		tcpSlots:      make(chan struct{}, 32),
	}, nil
}

// Start binds the DNS and API listeners and starts their loops. Listener
// bind failures are returned before any goroutine starts.
func (s *Server) Start(ctx context.Context) error {
	if ctx == nil {
		return errors.New("context must not be nil")
	}
	s.startMu.Lock()
	defer s.startMu.Unlock()
	if s.started {
		return errors.New("registrar server already started")
	}
	udpConn, err := net.ListenPacket("udp", s.dnsListen)
	if err != nil {
		return fmt.Errorf("listen registrar dns udp %s: %w", s.dnsListen, err)
	}
	tcpListener, err := net.Listen("tcp", s.dnsListen)
	if err != nil {
		_ = udpConn.Close()
		return fmt.Errorf("listen registrar dns tcp %s: %w", s.dnsListen, err)
	}
	apiListener, err := net.Listen("tcp", s.apiListen)
	if err != nil {
		_ = udpConn.Close()
		_ = tcpListener.Close()
		return fmt.Errorf("listen registrar api %s: %w", s.apiListen, err)
	}
	runCtx, cancel := context.WithCancel(ctx)
	s.udpConn = udpConn
	s.tcpListener = tcpListener
	s.apiListener = apiListener
	s.cancel = cancel
	s.httpServer = &http.Server{
		Handler:           s,
		ReadHeaderTimeout: 2 * time.Second,
		ReadTimeout:       5 * time.Second,
		WriteTimeout:      5 * time.Second,
		IdleTimeout:       30 * time.Second,
		MaxHeaderBytes:    16 << 10,
		ErrorLog:          log.New(io.Discard, "", 0),
	}
	s.started = true
	s.wg.Add(5)
	go func() {
		defer s.wg.Done()
		s.serveUDP(runCtx, udpConn)
	}()
	go func() {
		defer s.wg.Done()
		s.serveTCP(runCtx, tcpListener)
	}()
	go func() {
		defer s.wg.Done()
		if err := s.httpServer.Serve(apiListener); err != nil && !errors.Is(err, http.ErrServerClosed) {
			s.reportError(fmt.Errorf("registrar api serve: %w", err))
		}
	}()
	go func() {
		defer s.wg.Done()
		s.sweepLoop(runCtx)
	}()
	go func() {
		defer s.wg.Done()
		select {
		case <-runCtx.Done():
			s.closeOnce.Do(s.closeInternal)
		case <-s.stopCh:
		}
	}()
	return nil
}

// Close stops the listeners, server loops and background expiry sweep. It is
// safe to call more than once and before Start.
func (s *Server) Close() error {
	s.closeOnce.Do(s.closeInternal)
	s.wg.Wait()
	return nil
}

func (s *Server) closeInternal() {
	s.closed.Store(true)
	if s.cancel != nil {
		s.cancel()
	}
	select {
	case <-s.stopCh:
	default:
		close(s.stopCh)
	}
	if s.httpServer != nil {
		_ = s.httpServer.Close()
	} else if s.apiListener != nil {
		_ = s.apiListener.Close()
	}
	if s.udpConn != nil {
		_ = s.udpConn.Close()
	}
	if s.tcpListener != nil {
		_ = s.tcpListener.Close()
	}
	s.connMu.Lock()
	for conn := range s.tcpConns {
		_ = conn.Close()
	}
	s.connMu.Unlock()
}

// APIAddress returns the bound registrar API address after Start.
func (s *Server) APIAddress() string {
	if s.apiListener == nil {
		return s.apiListen
	}
	return s.apiListener.Addr().String()
}

// DNSAddress returns the bound DNS listener address after Start.
func (s *Server) DNSAddress() string {
	if s.tcpListener == nil {
		return s.dnsListen
	}
	return s.tcpListener.Addr().String()
}

func (s *Server) reportError(err error) {
	if err != nil && !s.closed.Load() {
		s.onError(err)
	}
}

func (s *Server) sweepLoop(ctx context.Context) {
	if s.sweepInterval <= 0 {
		<-ctx.Done()
		return
	}
	ticker := time.NewTicker(s.sweepInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			if err := s.ExpireDue(ctx); err != nil {
				s.reportError(err)
			}
		}
	}
}

// ExpireDue withdraws every locally expired registration. Entries are removed
// locally before the directory delete call so expired names fail closed even if
// the directory is unreachable; the directory lease also expires server-side.
func (s *Server) ExpireDue(ctx context.Context) error {
	if ctx == nil {
		ctx = context.Background()
	}
	now := s.clock()
	s.mu.Lock()
	names := make([]string, 0, len(s.active))
	for name := range s.active {
		names = append(names, name)
	}
	s.mu.Unlock()
	for _, name := range names {
		s.expireName(ctx, name, now)
	}
	return nil
}

func (s *Server) expireName(ctx context.Context, name string, now time.Time) {
	unlock := s.lockName(name)
	defer unlock()
	s.mu.Lock()
	entry := s.active[name]
	if entry == nil || now.Before(entry.expiresAt) {
		s.mu.Unlock()
		return
	}
	delete(s.active, name)
	generation := entry.generation
	s.mu.Unlock()
	callCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	if err := s.declarer.Delete(callCtx, name, generation); err != nil {
		s.reportError(fmt.Errorf("withdraw expired name %s: %w", name, err))
	}
}

func (s *Server) lockName(name string) func() {
	s.mu.Lock()
	entry := s.nameLocks[name]
	if entry == nil {
		entry = &nameLock{}
		s.nameLocks[name] = entry
	}
	entry.refs++
	s.mu.Unlock()
	entry.mu.Lock()
	return func() {
		entry.mu.Unlock()
		s.mu.Lock()
		entry.refs--
		if entry.refs == 0 && s.nameLocks[name] == entry {
			delete(s.nameLocks, name)
		}
		s.mu.Unlock()
	}
}

type declarationResponse struct {
	Name       string `json:"name"`
	Origin     string `json:"origin"`
	Generation int64  `json:"generation"`
	ExpiresAt  int64  `json:"expiresAt"`
}

type deleteResponse struct {
	Name    string `json:"name"`
	Deleted bool   `json:"deleted"`
}

type errorResponse struct {
	Error string `json:"error"`
}

type registerRequest struct {
	Name   *string `json:"name"`
	Origin *string `json:"origin"`
}

type nameRequest struct {
	Name *string `json:"name"`
}

func (s *Server) ServeHTTP(writer http.ResponseWriter, request *http.Request) {
	if !validHostHeader(request.Host, s.hostname) {
		writeJSON(writer, http.StatusMisdirectedRequest, errorResponse{Error: "misdirected request"})
		return
	}
	handler, known := s.apiHandler(request.URL.Path)
	if !known {
		writeJSON(writer, http.StatusNotFound, errorResponse{Error: "not found"})
		return
	}
	if request.Method != http.MethodPost {
		writer.Header().Set("Allow", http.MethodPost)
		writeJSON(writer, http.StatusMethodNotAllowed, errorResponse{Error: "method not allowed"})
		return
	}
	if !s.authorize(writer, request) {
		return
	}
	if !isJSONContentType(request.Header.Values("Content-Type")) {
		writeJSON(writer, http.StatusUnsupportedMediaType, errorResponse{Error: "unsupported media type"})
		return
	}
	body, ok := readBody(writer, request)
	if !ok {
		return
	}
	handler(writer, request, body)
}

func (s *Server) apiHandler(path string) (func(http.ResponseWriter, *http.Request, []byte), bool) {
	switch path {
	case "/api/register":
		return s.handleRegister, true
	case "/api/renew":
		return s.handleRenew, true
	case "/api/delete":
		return s.handleDelete, true
	default:
		return nil, false
	}
}

func (s *Server) authorize(writer http.ResponseWriter, request *http.Request) bool {
	values := request.Header.Values("Authorization")
	if len(values) == 1 {
		fields := strings.Fields(values[0])
		if len(fields) == 2 && strings.EqualFold(fields[0], "Bearer") &&
			subtle.ConstantTimeCompare([]byte(fields[1]), []byte(s.apiKey)) == 1 {
			return true
		}
	}
	now := s.clock()
	s.authMu.Lock()
	if now.Before(s.authBlockedUntil) {
		retryAfter := int(s.authBlockedUntil.Sub(now).Seconds())
		if retryAfter < 1 {
			retryAfter = 1
		}
		s.authMu.Unlock()
		writer.Header().Set("Retry-After", strconv.Itoa(retryAfter))
		writeJSON(writer, http.StatusTooManyRequests, errorResponse{Error: "too many failed attempts"})
		return false
	}
	s.authFailures++
	if s.authFailures > authFailureBudget {
		s.authFailures = 0
		s.authBlockedUntil = now.Add(maxRetryAfter * time.Second)
		s.authMu.Unlock()
		writer.Header().Set("Retry-After", strconv.Itoa(maxRetryAfter))
		writeJSON(writer, http.StatusTooManyRequests, errorResponse{Error: "too many failed attempts"})
		return false
	}
	s.authMu.Unlock()
	writer.Header().Set("WWW-Authenticate", "Bearer")
	writeJSON(writer, http.StatusUnauthorized, errorResponse{Error: "unauthorized"})
	return false
}

func readBody(writer http.ResponseWriter, request *http.Request) ([]byte, bool) {
	if request.Body == nil {
		return nil, false
	}
	defer request.Body.Close()
	body, err := io.ReadAll(io.LimitReader(request.Body, maxRequestBodyBytes+1))
	if err != nil {
		writeJSON(writer, http.StatusBadRequest, errorResponse{Error: "invalid body"})
		return nil, false
	}
	if len(body) > maxRequestBodyBytes {
		writeJSON(writer, http.StatusRequestEntityTooLarge, errorResponse{Error: "request too large"})
		return nil, false
	}
	return body, true
}

func (s *Server) handleRegister(
	writer http.ResponseWriter,
	request *http.Request,
	body []byte) {
	var payload registerRequest
	if err := decodeStrictJSON(body, &payload); err != nil ||
		payload.Name == nil || payload.Origin == nil {
		writeJSON(writer, http.StatusBadRequest, errorResponse{Error: "invalid registration"})
		return
	}
	name, err := validateName(*payload.Name)
	if err != nil {
		writeJSON(writer, http.StatusBadRequest, errorResponse{Error: "invalid name"})
		return
	}
	origin, err := validateOrigin(*payload.Origin)
	if err != nil {
		writeJSON(writer, http.StatusBadRequest, errorResponse{Error: "invalid origin"})
		return
	}
	unlock := s.lockName(name)
	defer unlock()
	s.mu.Lock()
	if _, exists := s.active[name]; exists {
		s.mu.Unlock()
		writeJSON(writer, http.StatusConflict, errorResponse{Error: "name already registered"})
		return
	}
	if len(s.active) >= maxActiveNames ||
		(len(s.generations) >= maxRecordedNames && s.generations[name] == 0) {
		s.mu.Unlock()
		writeJSON(writer, http.StatusServiceUnavailable, errorResponse{Error: "registrar full"})
		return
	}
	generation := s.generations[name] + 1
	s.mu.Unlock()
	declaration, err := s.declarer.Register(request.Context(), DeclarationRequest{
		Name:       name,
		Origin:     origin,
		Generation: generation,
		TTLSeconds: s.leaseSeconds,
	})
	if err != nil {
		s.reportError(fmt.Errorf("declare register %s: %w", name, err))
		writeJSON(writer, http.StatusBadGateway, errorResponse{Error: "declaration failed"})
		return
	}
	if declaration.Name != name || declaration.Generation != generation {
		writeJSON(writer, http.StatusBadGateway, errorResponse{Error: "declaration rejected"})
		return
	}
	now := s.clock()
	expiresAt := now.Add(s.leaseDuration)
	s.mu.Lock()
	s.active[name] = &registration{
		name:       name,
		origin:     origin,
		generation: generation,
		expiresAt:  expiresAt,
	}
	s.generations[name] = generation
	s.mu.Unlock()
	writeJSON(writer, http.StatusCreated, declarationResponse{
		Name:       name,
		Origin:     origin,
		Generation: generation,
		ExpiresAt:  expiresAt.UnixMilli(),
	})
}

func (s *Server) handleRenew(
	writer http.ResponseWriter,
	request *http.Request,
	body []byte) {
	var payload nameRequest
	if err := decodeStrictJSON(body, &payload); err != nil || payload.Name == nil {
		writeJSON(writer, http.StatusBadRequest, errorResponse{Error: "invalid renewal"})
		return
	}
	name, err := validateName(*payload.Name)
	if err != nil {
		writeJSON(writer, http.StatusBadRequest, errorResponse{Error: "invalid name"})
		return
	}
	unlock := s.lockName(name)
	defer unlock()
	now := s.clock()
	s.mu.Lock()
	entry := s.active[name]
	if entry == nil || !now.Before(entry.expiresAt) {
		if entry != nil {
			delete(s.active, name)
		}
		s.mu.Unlock()
		writeJSON(writer, http.StatusNotFound, errorResponse{Error: "not found"})
		return
	}
	origin := entry.origin
	generation := entry.generation
	s.mu.Unlock()
	declaration, err := s.declarer.Renew(request.Context(), DeclarationRequest{
		Name:       name,
		Origin:     origin,
		Generation: generation,
		TTLSeconds: s.leaseSeconds,
	})
	if err != nil {
		s.reportError(fmt.Errorf("declare renew %s: %w", name, err))
		writeJSON(writer, http.StatusBadGateway, errorResponse{Error: "declaration failed"})
		return
	}
	if declaration.Name != name || declaration.Generation != generation {
		writeJSON(writer, http.StatusBadGateway, errorResponse{Error: "declaration rejected"})
		return
	}
	expiresAt := now.Add(s.leaseDuration)
	s.mu.Lock()
	if current := s.active[name]; current != nil && current.generation == generation {
		current.expiresAt = expiresAt
	}
	s.mu.Unlock()
	writeJSON(writer, http.StatusOK, declarationResponse{
		Name:       name,
		Origin:     origin,
		Generation: generation,
		ExpiresAt:  expiresAt.UnixMilli(),
	})
}

func (s *Server) handleDelete(
	writer http.ResponseWriter,
	request *http.Request,
	body []byte) {
	var payload nameRequest
	if err := decodeStrictJSON(body, &payload); err != nil || payload.Name == nil {
		writeJSON(writer, http.StatusBadRequest, errorResponse{Error: "invalid delete"})
		return
	}
	name, err := validateName(*payload.Name)
	if err != nil {
		writeJSON(writer, http.StatusBadRequest, errorResponse{Error: "invalid name"})
		return
	}
	unlock := s.lockName(name)
	defer unlock()
	now := s.clock()
	s.mu.Lock()
	entry := s.active[name]
	if entry == nil || !now.Before(entry.expiresAt) {
		if entry != nil {
			delete(s.active, name)
		}
		s.mu.Unlock()
		writeJSON(writer, http.StatusNotFound, errorResponse{Error: "not found"})
		return
	}
	generation := entry.generation
	s.mu.Unlock()
	if err := s.declarer.Delete(request.Context(), name, generation); err != nil {
		s.reportError(fmt.Errorf("declare delete %s: %w", name, err))
		writeJSON(writer, http.StatusBadGateway, errorResponse{Error: "declaration failed"})
		return
	}
	s.mu.Lock()
	if current := s.active[name]; current != nil && current.generation == generation {
		delete(s.active, name)
	}
	s.mu.Unlock()
	writeJSON(writer, http.StatusOK, deleteResponse{Name: name, Deleted: true})
}

func isJSONContentType(values []string) bool {
	if len(values) != 1 {
		return false
	}
	mediaType, params, err := mime.ParseMediaType(values[0])
	if err != nil || !strings.EqualFold(mediaType, "application/json") {
		return false
	}
	for key, value := range params {
		if !strings.EqualFold(key, "charset") || !strings.EqualFold(value, "utf-8") {
			return false
		}
	}
	return true
}

func validHostHeader(host, hostname string) bool {
	if host == "" || strings.ContainsAny(host, "/\\@ \t\r\n") {
		return false
	}
	candidate := host
	if strings.Contains(host, ":") {
		parsedHost, port, err := net.SplitHostPort(host)
		if err != nil || parsedHost == "" || port == "" {
			return false
		}
		for index := 0; index < len(port); index++ {
			if port[index] < '0' || port[index] > '9' {
				return false
			}
		}
		value, err := strconv.Atoi(port)
		if err != nil || value < 1 || value > 65535 {
			return false
		}
		candidate = parsedHost
	}
	return strings.EqualFold(candidate, hostname)
}

func writeJSON(writer http.ResponseWriter, status int, value any) {
	payload, err := json.Marshal(value)
	if err != nil {
		http.Error(writer, "internal error", http.StatusInternalServerError)
		return
	}
	writer.Header().Set("Content-Type", "application/json; charset=utf-8")
	writer.Header().Set("Cache-Control", "no-store")
	writer.WriteHeader(status)
	_, _ = writer.Write(append(payload, '\n'))
}

func decodeStrictJSON(data []byte, target any) error {
	if len(data) == 0 {
		return errors.New("empty JSON body")
	}
	if err := rejectDuplicateJSONKeys(data); err != nil {
		return err
	}
	decoder := json.NewDecoder(strings.NewReader(string(data)))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(target); err != nil {
		return err
	}
	var extra any
	if err := decoder.Decode(&extra); !errors.Is(err, io.EOF) {
		if err == nil {
			return errors.New("trailing JSON value")
		}
		return err
	}
	return nil
}

type jsonObjectFrame struct {
	object    bool
	expectKey bool
	keys      map[string]bool
}

func rejectDuplicateJSONKeys(data []byte) error {
	decoder := json.NewDecoder(strings.NewReader(string(data)))
	var stack []jsonObjectFrame
	for {
		token, err := decoder.Token()
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil {
			return err
		}
		if delimiter, ok := token.(json.Delim); ok {
			switch delimiter {
			case '{':
				stack = append(stack, jsonObjectFrame{object: true, expectKey: true, keys: map[string]bool{}})
			case '[':
				stack = append(stack, jsonObjectFrame{})
			case '}', ']':
				if len(stack) == 0 {
					return errors.New("unexpected closing delimiter")
				}
				stack = stack[:len(stack)-1]
				if len(stack) > 0 && stack[len(stack)-1].object {
					stack[len(stack)-1].expectKey = true
				}
			}
			continue
		}
		if len(stack) == 0 {
			continue
		}
		top := &stack[len(stack)-1]
		if top.object && top.expectKey {
			key, ok := token.(string)
			if !ok {
				return errors.New("object key must be a string")
			}
			if top.keys[key] {
				return fmt.Errorf("duplicate JSON key %q", key)
			}
			top.keys[key] = true
			top.expectKey = false
			continue
		}
		if top.object {
			top.expectKey = true
		}
	}
}
