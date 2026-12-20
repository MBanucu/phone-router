// Package quicpublisher implements the publisher-side QUIC v1/TLS 1.3
// listener for the directory data plane (decision 0168, issue #408).
//
// The listener binds UDP (loopback by default), terminates TLS with a
// configured certificate, validates the PRQ1 stream header, and relays each
// stream to the configured origin loopback port. It never accepts an
// arbitrary target host or port.
package quicpublisher

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"time"

	"github.com/quic-go/quic-go"

	"github.com/MBanucu/phone-router/agent/quicstream"
	"github.com/MBanucu/phone-router/agent/quictransport"
)

const (
	defaultListenAddr    = "127.0.0.1:0"
	defaultDialTimeout   = 5 * time.Second
	defaultOriginTimeout = 5 * time.Second
)

// Config configures one publisher QUIC listener.
type Config struct {
	// ListenAddr is the UDP address to bind. It defaults to loopback.
	ListenAddr string
	// IdleTimeout bounds idle QUIC connections. Zero selects the default.
	IdleTimeout time.Duration
	// CertFile and KeyFile are the TLS certificate and private key. The key
	// file must have mode 0600.
	CertFile string
	KeyFile  string
	// Services maps a lowercase directory name to its origin loopback port.
	Services map[string]int
	// OnListen is called with the bound address.
	OnListen func(net.Addr)
	// OnError is called with non-fatal listener errors.
	OnError func(error)
}

// Server is a publisher QUIC listener.
type Server struct {
	config   Config
	cert     tls.Certificate
	listener *quic.Listener
}

// New validates the configuration and prepares the listener. No socket is
// opened until ListenAndServe is called.
func New(cfg Config) (*Server, error) {
	return NewServer(cfg)
}

// NewServer validates the configuration and prepares the listener.
func NewServer(cfg Config) (*Server, error) {
	if cfg.ListenAddr == "" {
		cfg.ListenAddr = defaultListenAddr
	}
	if len(cfg.Services) == 0 {
		return nil, errors.New("quic publisher: at least one service is required")
	}
	for name, port := range cfg.Services {
		if err := validateServiceName(name); err != nil {
			return nil, fmt.Errorf("quic publisher: invalid service %q: %w", name, err)
		}
		if port <= 0 || port > 65535 {
			return nil, fmt.Errorf("quic publisher: invalid origin port %d for %s", port, name)
		}
	}
	if cfg.CertFile == "" || cfg.KeyFile == "" {
		return nil, errors.New("quic publisher: certFile and keyFile are required")
	}
	info, err := os.Stat(cfg.KeyFile)
	if err != nil {
		return nil, fmt.Errorf("quic publisher: stat key file: %w", err)
	}
	if info.Mode().Perm()&0o077 != 0 {
		return nil, fmt.Errorf("quic publisher: key file %s must have mode 0600", cfg.KeyFile)
	}
	cert, err := tls.LoadX509KeyPair(cfg.CertFile, cfg.KeyFile)
	if err != nil {
		return nil, fmt.Errorf("quic publisher: load certificate: %w", err)
	}
	if len(cert.Certificate) == 0 {
		return nil, errors.New("quic publisher: certificate is empty")
	}
	return &Server{config: cfg, cert: cert}, nil
}

// ListenAndServe binds UDP and serves QUIC connections until ctx is done.
func (s *Server) ListenAndServe(ctx context.Context) error {
	if ctx == nil {
		return errors.New("quic publisher: context must not be nil")
	}
	quicConfig, err := quictransport.Config(s.config.IdleTimeout)
	if err != nil {
		return err
	}
	tlsConfig := &tls.Config{
		Certificates: []tls.Certificate{s.cert},
		NextProtos:   []string{quictransport.ALPN},
		MinVersion:   tls.VersionTLS13,
		GetCertificate: func(hello *tls.ClientHelloInfo) (*tls.Certificate, error) {
			if _, ok := s.config.Services[hello.ServerName]; !ok {
				return nil, fmt.Errorf("quic publisher: unknown SNI %q", hello.ServerName)
			}
			cert := s.cert
			return &cert, nil
		},
	}
	listener, err := quic.ListenAddr(s.config.ListenAddr, tlsConfig, quicConfig)
	if err != nil {
		return fmt.Errorf("quic publisher: listen: %w", err)
	}
	s.listener = listener
	if s.config.OnListen != nil {
		s.config.OnListen(listener.Addr())
	}
	defer listener.Close()

	for {
		conn, err := listener.Accept(ctx)
		if err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			if s.config.OnError != nil {
				s.config.OnError(err)
			}
			continue
		}
		go s.handleConn(ctx, conn)
	}
}

// Close stops the listener.
func (s *Server) Close() error {
	if s.listener != nil {
		return s.listener.Close()
	}
	return nil
}

// Addr returns the bound address, if listening.
func (s *Server) Addr() net.Addr {
	if s.listener != nil {
		return s.listener.Addr()
	}
	return nil
}

func (s *Server) handleConn(ctx context.Context, conn *quic.Conn) {
	defer conn.CloseWithError(0, "done")
	for {
		stream, err := conn.AcceptStream(ctx)
		if err != nil {
			return
		}
		go s.handleStream(ctx, conn, stream)
	}
}

func (s *Server) handleStream(ctx context.Context, conn *quic.Conn, stream *quic.Stream) {
	defer stream.Close()
	header, err := quicstream.ReadHeader(stream)
	if err != nil {
		stream.CancelWrite(1)
		return
	}
	port, ok := s.config.Services[header.Name]
	if !ok {
		stream.CancelWrite(1)
		return
	}
	// SNI check.
	state := conn.ConnectionState()
	if state.TLS.ServerName != "" && state.TLS.ServerName != header.Name {
		stream.CancelWrite(1)
		return
	}
	switch header.Type {
	case quicstream.TypeProbe:
		s.handleProbe(stream, port)
	case quicstream.TypeData:
		s.handleData(ctx, stream, port)
	}
}

func (s *Server) handleProbe(stream *quic.Stream, port int) {
	status := quicstream.ProbeFailed
	dialer := net.Dialer{Timeout: defaultDialTimeout}
	conn, err := dialer.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", port))
	if err == nil {
		status = quicstream.ProbeEstablished
		conn.Close()
	}
	_ = quicstream.WriteProbeStatus(stream, status)
}

func (s *Server) handleData(ctx context.Context, stream *quic.Stream, port int) {
	dialer := net.Dialer{Timeout: defaultDialTimeout}
	origin, err := dialer.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", port))
	if err != nil {
		return
	}
	defer origin.Close()

	// Relay both directions, preserving half-close.
	done := make(chan struct{}, 2)
	go func() {
		io.Copy(origin, stream)
		if tc, ok := origin.(*net.TCPConn); ok {
			tc.CloseWrite()
		}
		done <- struct{}{}
	}()
	go func() {
		io.Copy(stream, origin)
		stream.Close()
		done <- struct{}{}
	}()
	select {
	case <-done:
	case <-ctx.Done():
	}
	<-done
}

func validateServiceName(name string) error {
	if name == "" {
		return errors.New("empty")
	}
	for _, label := range splitLabels(name) {
		if err := validateLabel(label); err != nil {
			return err
		}
	}
	return nil
}

func splitLabels(name string) []string {
	var labels []string
	start := 0
	for i := 0; i <= len(name); i++ {
		if i == len(name) || name[i] == '.' {
			labels = append(labels, name[start:i])
			start = i + 1
		}
	}
	return labels
}

func validateLabel(label string) error {
	if label == "" {
		return errors.New("empty label")
	}
	if len(label) > 63 {
		return errors.New("label too long")
	}
	if label[0] == '-' || label[len(label)-1] == '-' {
		return errors.New("label starts or ends with hyphen")
	}
	for i := 0; i < len(label); i++ {
		c := label[i]
		if !(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-') {
			return errors.New("invalid character")
		}
	}
	return nil
}
