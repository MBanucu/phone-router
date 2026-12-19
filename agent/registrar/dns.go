package registrar

import (
	"context"
	"errors"
	"net"
	"strings"
	"time"

	"github.com/MBanucu/phone-router/agent/dnswire"
)

const dnsRecordTTL = 60

func (s *Server) serveUDP(ctx context.Context, conn net.PacketConn) {
	buffer := make([]byte, dnswire.MaxPacketSize)
	for {
		n, address, err := conn.ReadFrom(buffer)
		if err != nil {
			if ctx.Err() == nil && !errors.Is(err, net.ErrClosed) {
				s.reportError(err)
			}
			return
		}
		query := append([]byte(nil), buffer[:n]...)
		response := s.answerDNS(query)
		if len(response) == 0 {
			continue
		}
		if _, err := conn.WriteTo(response, address); err != nil && !errors.Is(err, net.ErrClosed) {
			s.reportError(err)
		}
	}
}

func (s *Server) serveTCP(ctx context.Context, listener net.Listener) {
	for {
		conn, err := listener.Accept()
		if err != nil {
			if ctx.Err() == nil && !errors.Is(err, net.ErrClosed) {
				s.reportError(err)
			}
			return
		}
		select {
		case s.tcpSlots <- struct{}{}:
		default:
			_ = conn.Close()
			continue
		}
		s.trackConn(conn, true)
		s.wg.Add(1)
		go func() {
			defer s.wg.Done()
			defer func() {
				<-s.tcpSlots
				s.trackConn(conn, false)
				_ = conn.Close()
			}()
			s.serveTCPConn(conn)
		}()
	}
}

func (s *Server) trackConn(conn net.Conn, add bool) {
	s.connMu.Lock()
	defer s.connMu.Unlock()
	if add {
		s.tcpConns[conn] = struct{}{}
	} else {
		delete(s.tcpConns, conn)
	}
}

func (s *Server) serveTCPConn(conn net.Conn) {
	if err := conn.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
		return
	}
	query, err := dnswire.ReadTCPMessage(conn)
	if err != nil {
		return
	}
	response := s.answerDNS(query)
	if len(response) == 0 {
		return
	}
	if err := dnswire.WriteTCPMessage(conn, response); err != nil && !errors.Is(err, net.ErrClosed) {
		s.reportError(err)
	}
}

func (s *Server) answerDNS(query []byte) []byte {
	if len(query) < 2 {
		return nil
	}
	parsed, err := dnswire.ParseQuery(query)
	if err != nil {
		return dnswire.BuildErrorResponse(query, dnswire.Response{RCode: dnswire.RCodeFormErr})
	}
	if parsed.Opcode() != 0 {
		return dnswire.BuildErrorResponse(query, dnswire.Response{RCode: dnswire.RCodeFormErr})
	}
	if parsed.Class != dnswire.ClassIN || !strings.EqualFold(parsed.Name, s.hostname) {
		return s.dnsResponse(parsed, nil, dnswire.RCodeRefused)
	}
	if parsed.Type == dnswire.TypeA {
		return s.dnsResponse(parsed, []dnswire.Answer{{
			Type: dnswire.TypeA,
			TTL:  dnsRecordTTL,
			Data: []byte{127, 0, 0, 1},
		}}, dnswire.RCodeNoError)
	}
	return s.dnsResponse(parsed, nil, dnswire.RCodeNoError)
}

func (s *Server) dnsResponse(
	query dnswire.Query,
	answers []dnswire.Answer,
	rcode dnswire.RCode) []byte {
	response, err := dnswire.BuildResponse(query, dnswire.Response{
		Answers:       answers,
		RCode:         rcode,
		Authoritative: rcode == dnswire.RCodeNoError,
	})
	if err != nil {
		s.reportError(err)
		fallback, fallbackErr := dnswire.BuildResponse(query, dnswire.Response{
			RCode: dnswire.RCodeServFail,
		})
		if fallbackErr != nil {
			s.reportError(fallbackErr)
			return nil
		}
		return fallback
	}
	return response
}
