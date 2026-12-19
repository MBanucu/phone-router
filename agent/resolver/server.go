package resolver

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/dnswire"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const maxConcurrentQueries = 64

// Run binds the loopback UDP listener and serves DNS queries until ctx is cancelled.
func (s *Server) Run(ctx context.Context) error {
	if ctx == nil {
		return errors.New("context must not be nil")
	}
	conn, err := net.ListenPacket("udp", s.listen)
	if err != nil {
		return fmt.Errorf("listen resolver %s: %w", s.listen, err)
	}
	defer conn.Close()
	if s.onListening != nil {
		s.onListening(conn.LocalAddr().String())
	}
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	slots := make(chan struct{}, maxConcurrentQueries)
	buffer := make([]byte, dnswire.MaxPacketSize)
	for {
		n, addr, err := conn.ReadFrom(buffer)
		if err != nil {
			if ctx.Err() != nil {
				return ctx.Err()
			}
			return fmt.Errorf("read resolver socket: %w", err)
		}
		packet := append([]byte(nil), buffer[:n]...)
		select {
		case slots <- struct{}{}:
			go func() {
				defer func() { <-slots }()
				s.servePacket(packetRequest{ctx: ctx, conn: conn, addr: addr, packet: packet})
			}()
		default:
			// Drop under overload instead of blocking the read loop or peers.
		}
	}
}

type packetRequest struct {
	ctx    context.Context
	conn   net.PacketConn
	addr   net.Addr
	packet []byte
}

func (s *Server) servePacket(request packetRequest) {
	defer func() {
		if recovered := recover(); recovered != nil {
			s.warn(fmt.Sprintf("recovered from resolver packet panic: %v", recovered))
		}
	}()
	if len(request.packet) < dnswire.HeaderSize || request.packet[2]&0x80 != 0 {
		return
	}
	query, err := dnswire.ParseQuery(request.packet)
	if err != nil {
		s.writeResponse(request, dnswire.BuildErrorResponse(request.packet, dnswire.Response{
			RCode:              dnswire.RCodeFormErr,
			RecursionAvailable: true,
		}))
		return
	}
	if query.Opcode() != 0 {
		s.sendResponse(request, query, nil, dnswire.RCodeNotImp, false)
		return
	}
	directoryName, owned, valid := s.directoryNameFor(query.Labels)
	if !owned {
		s.forward(request, query)
		return
	}
	if !valid {
		s.sendResponse(request, query, nil, dnswire.RCodeNXDomain, true)
		return
	}
	if query.Class != dnswire.ClassIN {
		s.sendResponse(request, query, nil, dnswire.RCodeRefused, true)
		return
	}
	s.answerDirectoryQuery(request, query, directoryName)
}

func (s *Server) sendResponse(
	request packetRequest,
	query dnswire.Query,
	answers []dnswire.Answer,
	rcode dnswire.RCode,
	authoritative bool) {
	response, err := dnswire.BuildResponse(query, dnswire.Response{
		Answers:            answers,
		RCode:              rcode,
		Authoritative:      authoritative,
		RecursionAvailable: true,
	})
	if err != nil {
		s.warn(fmt.Sprintf("build DNS response for %s: %v", query.Name, err))
		response, err = dnswire.BuildResponse(query, dnswire.Response{
			RCode:              dnswire.RCodeServFail,
			Authoritative:      authoritative,
			RecursionAvailable: true,
		})
		if err != nil {
			s.warn(fmt.Sprintf("build SERVFAIL DNS response for %s: %v", query.Name, err))
			return
		}
	}
	s.writeResponse(request, response)
}

func (s *Server) answerDirectoryQuery(request packetRequest, query dnswire.Query, service string) {
	queryCtx, cancel := context.WithTimeout(request.ctx, s.queryTimeout)
	defer cancel()
	lookup, err := s.Resolve(queryCtx, service)
	if err != nil {
		rcode := dnswire.RCodeServFail
		if errors.Is(err, resolve.ErrNotFound) {
			rcode = dnswire.RCodeNXDomain
		} else {
			s.warn(fmt.Sprintf("resolve %s: %v", service, err))
		}
		s.sendResponse(request, query, nil, rcode, true)
		return
	}
	remainingMillis := lookup.ExpiresAt - s.now().UnixMilli()
	if remainingMillis <= 0 {
		s.sendResponse(request, query, nil, dnswire.RCodeNXDomain, true)
		return
	}
	ttl := uint32(remainingMillis / 1000)
	if ttl == 0 {
		ttl = 1
	}
	if ttl > s.recordTTL {
		ttl = s.recordTTL
	}
	answers := s.answerRecords(query.Type, ttl)
	s.sendResponse(request, query, answers, dnswire.RCodeNoError, true)
}

func (s *Server) answerRecords(queryType dnswire.Type, ttl uint32) []dnswire.Answer {
	if queryType != s.answerType {
		return nil
	}
	return []dnswire.Answer{{
		Type: s.answerType,
		TTL:  ttl,
		Data: append([]byte(nil), s.answerIP...),
	}}
}

func (s *Server) directoryNameFor(labels []string) (string, bool, bool) {
	if len(labels) < len(s.suffixLabels) {
		return "", false, false
	}
	offset := len(labels) - len(s.suffixLabels)
	lowered := make([]string, len(labels))
	for index, label := range labels {
		lowered[index] = strings.ToLower(label)
	}
	for index, suffixLabel := range s.suffixLabels {
		if lowered[offset+index] != suffixLabel {
			return "", false, false
		}
	}
	if offset == 0 {
		return "", true, false
	}
	serviceLabel := strings.Join(lowered[:offset], ".")
	if err := config.ValidateServiceName(serviceLabel); err != nil {
		return "", true, false
	}
	return strings.Join(lowered, "."), true, true
}

func (s *Server) forward(request packetRequest, query dnswire.Query) {
	response, err := s.forwardUpstream(request.ctx, request.packet)
	if err != nil {
		// Do not log the query name: upstream DNS privacy stays with the operator.
		s.warn(fmt.Sprintf("forward upstream DNS query failed: %v", err))
		s.sendResponse(request, query, nil, dnswire.RCodeServFail, false)
		return
	}
	s.writeResponse(request, response)
}

// forwardUpstream sends one non-directory query to upstreamDoH when configured.
// A configured UDP upstream is an explicit fallback only when DoH fails;
// DoH-only deployments fail closed instead of leaking plaintext DNS. Answers
// are forwarded uncached so upstream TTLs stay authoritative.
func (s *Server) forwardUpstream(ctx context.Context, packet []byte) ([]byte, error) {
	if s.upstreamDoH != "" {
		response, err := s.forwardDoH(ctx, packet)
		if err == nil {
			return response, nil
		}
		if s.upstream == "" {
			return nil, err
		}
		response, fallbackErr := s.forwardUDP(ctx, packet)
		if fallbackErr != nil {
			return nil, fmt.Errorf("DoH failed (%v); UDP fallback failed (%v)", err, fallbackErr)
		}
		return response, nil
	}
	return s.forwardUDP(ctx, packet)
}

func (s *Server) forwardUDP(ctx context.Context, packet []byte) ([]byte, error) {
	dialCtx, cancel := context.WithTimeout(ctx, s.forwardTimeout)
	defer cancel()
	var dialer net.Dialer
	conn, err := dialer.DialContext(dialCtx, "udp", s.upstream)
	if err != nil {
		return nil, err
	}
	defer conn.Close()
	deadline := time.Now().Add(s.forwardTimeout)
	if ctxDeadline, ok := ctx.Deadline(); ok && ctxDeadline.Before(deadline) {
		deadline = ctxDeadline
	}
	if err := conn.SetDeadline(deadline); err != nil {
		return nil, err
	}
	stop := context.AfterFunc(ctx, func() { conn.SetDeadline(time.Now()) })
	defer stop()
	if _, err := conn.Write(packet); err != nil {
		return nil, err
	}
	response := make([]byte, dnswire.MaxPacketSize)
	n, err := conn.Read(response)
	if err != nil {
		return nil, err
	}
	if err := dnswire.ValidateResponse(packet, response[:n]); err != nil {
		return nil, err
	}
	return append([]byte(nil), response[:n]...), nil
}

func (s *Server) forwardDoH(ctx context.Context, packet []byte) ([]byte, error) {
	dohCtx, cancel := context.WithTimeout(ctx, s.forwardTimeout)
	defer cancel()
	request, err := http.NewRequestWithContext(dohCtx, http.MethodPost, s.upstreamDoH, bytes.NewReader(packet))
	if err != nil {
		return nil, err
	}
	request.Header.Set("Content-Type", "application/dns-message")
	request.Header.Set("Accept", "application/dns-message")
	response, err := s.dohClient.Do(request)
	if err != nil {
		return nil, err
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("DoH upstream returned HTTP %d", response.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(response.Body, dnswire.MaxPacketSize+1))
	if err != nil {
		return nil, err
	}
	if len(body) > dnswire.MaxPacketSize {
		return nil, errors.New("DoH response exceeds the resolver buffer")
	}
	if err := dnswire.ValidateResponse(packet, body); err != nil {
		return nil, err
	}
	return append([]byte(nil), body...), nil
}

func (s *Server) writeResponse(request packetRequest, response []byte) {
	if len(response) == 0 || request.ctx.Err() != nil {
		return
	}
	if _, err := request.conn.WriteTo(response, request.addr); err != nil && request.ctx.Err() == nil {
		s.warn(fmt.Sprintf("write DNS response: %v", err))
	}
}
