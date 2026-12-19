package resolver

import (
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"strings"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const (
	maxDNSPacketSize     = 4096
	maxConcurrentQueries = 64
)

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
	buffer := make([]byte, maxDNSPacketSize)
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
	if len(request.packet) < dnsHeaderSize || request.packet[2]&0x80 != 0 {
		return
	}
	query, err := parseDNSQuery(request.packet)
	if err != nil {
		s.writeResponse(request, buildDNSError(request.packet, rcodeFormErr))
		return
	}
	if query.Flags&0x7800 != 0 {
		s.writeResponse(request, buildDNSResponse(query, request.packet, nil, rcodeNotImp, false))
		return
	}
	service, owned, valid := s.serviceForName(query.Labels)
	if !owned {
		s.forward(request, query)
		return
	}
	if !valid {
		s.writeResponse(request, buildDNSResponse(query, request.packet, nil, rcodeNXDomain, true))
		return
	}
	if query.Class != dnsClassIN {
		s.writeResponse(request, buildDNSResponse(query, request.packet, nil, rcodeRefused, true))
		return
	}
	s.answerDirectoryQuery(request, query, service)
}

func (s *Server) answerDirectoryQuery(request packetRequest, query dnsQuery, service string) {
	queryCtx, cancel := context.WithTimeout(request.ctx, s.queryTimeout)
	defer cancel()
	lookup, err := s.Resolve(queryCtx, service)
	if err != nil {
		rcode := rcodeServFail
		if errors.Is(err, resolve.ErrNotFound) {
			rcode = rcodeNXDomain
		} else {
			s.warn(fmt.Sprintf("resolve %s: %v", service, err))
		}
		s.writeResponse(request, buildDNSResponse(query, request.packet, nil, rcode, true))
		return
	}
	remainingMillis := lookup.ExpiresAt - s.now().UnixMilli()
	if remainingMillis <= 0 {
		s.writeResponse(request, buildDNSResponse(query, request.packet, nil, rcodeNXDomain, true))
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
	s.writeResponse(request, buildDNSResponse(query, request.packet, answers, rcodeNoError, true))
}

func (s *Server) answerRecords(queryType uint16, ttl uint32) []dnsAnswer {
	if queryType != s.answerType {
		return nil
	}
	return []dnsAnswer{{
		Type: s.answerType,
		TTL:  ttl,
		Data: append([]byte(nil), s.answerIP...),
	}}
}

func (s *Server) serviceForName(labels []string) (string, bool, bool) {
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
	service := strings.Join(lowered[:offset], ".")
	if err := config.ValidateServiceName(service); err != nil {
		return service, true, false
	}
	return service, true, true
}

func (s *Server) forward(request packetRequest, query dnsQuery) {
	response, err := s.forwardUDP(request.ctx, request.packet)
	if err != nil {
		s.warn(fmt.Sprintf("forward %s to %s: %v", query.Name, s.upstream, err))
		s.writeResponse(request, buildDNSResponse(query, request.packet, nil, rcodeServFail, false))
		return
	}
	s.writeResponse(request, response)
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
	response := make([]byte, maxDNSPacketSize)
	n, err := conn.Read(response)
	if err != nil {
		return nil, err
	}
	if err := validateUpstreamResponse(packet, response[:n], n); err != nil {
		return nil, err
	}
	return append([]byte(nil), response[:n]...), nil
}

func validateUpstreamResponse(query, response []byte, length int) error {
	if length < dnsHeaderSize {
		return errors.New("upstream response is shorter than a DNS header")
	}
	if length == maxDNSPacketSize {
		return errors.New("upstream response exceeds the resolver buffer")
	}
	if binary.BigEndian.Uint16(response[0:2]) != binary.BigEndian.Uint16(query[0:2]) {
		return errors.New("upstream response transaction id does not match")
	}
	if response[2]&0x80 == 0 {
		return errors.New("upstream packet is not a response")
	}
	return nil
}

func (s *Server) writeResponse(request packetRequest, response []byte) {
	if len(response) == 0 || request.ctx.Err() != nil {
		return
	}
	if _, err := request.conn.WriteTo(response, request.addr); err != nil && request.ctx.Err() == nil {
		s.warn(fmt.Sprintf("write DNS response: %v", err))
	}
}
