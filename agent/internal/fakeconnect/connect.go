// Package fakeconnect is a loopback HTTP CONNECT proxy fixture for tests.
package fakeconnect

import (
	"bufio"
	"io"
	"net"
	"strconv"
	"strings"
	"sync"
)

// Request is one CONNECT request received by the fake proxy.
type Request struct {
	Method string
	Target string
	Auth   string
}

// Server is a controllable fake HTTP CONNECT proxy bound to loopback.
type Server struct {
	Listener net.Listener

	mutex    sync.Mutex
	requests []Request
	response func(Request) string
	dial     func(target string) (net.Conn, error)
	closed   chan struct{}
}

// New starts a fake proxy that maps CONNECT targets with dial and answers with
// response. A nil response answers 200 for every request; a nil dial connects
// to the requested target directly.
func New(dial func(target string) (net.Conn, error), response func(Request) string) (*Server, error) {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	server := &Server{
		Listener: listener,
		response: response,
		dial:     dial,
		closed:   make(chan struct{}),
	}
	go server.serve()
	return server, nil
}

// URL returns the loopback proxy URL.
func (s *Server) URL() string { return "http://" + s.Listener.Addr().String() }

// Requests returns a copy of every CONNECT request seen so far.
func (s *Server) Requests() []Request {
	s.mutex.Lock()
	defer s.mutex.Unlock()
	return append([]Request(nil), s.requests...)
}

// Close stops accepting connections and closes the listener.
func (s *Server) Close() {
	select {
	case <-s.closed:
		return
	default:
	}
	close(s.closed)
	_ = s.Listener.Close()
}

func (s *Server) serve() {
	for {
		connection, err := s.Listener.Accept()
		if err != nil {
			return
		}
		go s.handle(connection)
	}
}

func (s *Server) handle(client net.Conn) {
	defer client.Close()
	reader := bufio.NewReader(client)
	line, err := reader.ReadString('\n')
	if err != nil {
		return
	}
	fields := strings.Fields(strings.TrimSpace(line))
	if len(fields) < 3 {
		return
	}
	request := Request{Method: fields[0], Target: fields[1]}
	for {
		header, err := reader.ReadString('\n')
		if err != nil {
			return
		}
		trimmed := strings.TrimRight(header, "\r\n")
		if trimmed == "" {
			break
		}
		if name, value, found := strings.Cut(trimmed, ":"); found &&
			strings.EqualFold(strings.TrimSpace(name), "Proxy-Authorization") {
			request.Auth = strings.TrimSpace(value)
		}
	}
	s.mutex.Lock()
	s.requests = append(s.requests, request)
	responseFn := s.response
	dialFn := s.dial
	s.mutex.Unlock()
	raw := "HTTP/1.1 200 Connection Established\r\n\r\n"
	if responseFn != nil {
		raw = responseFn(request)
	}
	if !connectSucceeded(raw) {
		_, _ = io.WriteString(client, raw)
		return
	}
	var upstream net.Conn
	if dialFn != nil {
		upstream, err = dialFn(request.Target)
	} else {
		upstream, err = net.Dial("tcp", request.Target)
	}
	if err != nil {
		_, _ = io.WriteString(client, "HTTP/1.1 502 Bad Gateway\r\n\r\n")
		return
	}
	defer upstream.Close()
	if _, err := io.WriteString(client, raw); err != nil {
		return
	}
	done := make(chan struct{}, 2)
	go func() {
		_, _ = io.Copy(upstream, reader)
		closeWrite(upstream)
		done <- struct{}{}
	}()
	go func() {
		_, _ = io.Copy(client, upstream)
		closeWrite(client)
		done <- struct{}{}
	}()
	<-done
	<-done
}

func connectSucceeded(raw string) bool {
	line, _, _ := strings.Cut(raw, "\n")
	fields := strings.Fields(line)
	if len(fields) < 2 || !strings.HasPrefix(fields[0], "HTTP/") || len(fields[1]) != 3 {
		return false
	}
	status, err := strconv.Atoi(fields[1])
	return err == nil && status >= 200 && status <= 299
}

func closeWrite(connection net.Conn) {
	if halfCloser, ok := connection.(interface{ CloseWrite() error }); ok {
		_ = halfCloser.CloseWrite()
	}
}
