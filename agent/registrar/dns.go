package registrar

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"strings"
	"time"
)

const (
	dnsHeaderLength  = 12
	maxDNSQueryBytes = 4096
	dnsRecordTTL     = 60
	dnsClassIN       = 1
	dnsTypeA         = 1
	dnsTypeAAAA      = 28
	dnsRcodeNoError  = 0
	dnsRcodeFormErr  = 1
	dnsRcodeRefused  = 5
)

func (s *Server) serveUDP(ctx context.Context, conn net.PacketConn) {
	buffer := make([]byte, maxDNSQueryBytes)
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
	var length [2]byte
	if _, err := io.ReadFull(conn, length[:]); err != nil {
		return
	}
	size := int(binary.BigEndian.Uint16(length[:]))
	if size < 2 || size > maxDNSQueryBytes {
		return
	}
	query := make([]byte, size)
	if _, err := io.ReadFull(conn, query); err != nil {
		return
	}
	response := s.answerDNS(query)
	if len(response) == 0 || len(response) > 65535 {
		return
	}
	framed := make([]byte, 2+len(response))
	binary.BigEndian.PutUint16(framed[:2], uint16(len(response)))
	copy(framed[2:], response)
	if _, err := conn.Write(framed); err != nil && !errors.Is(err, net.ErrClosed) {
		s.reportError(err)
	}
}

func (s *Server) answerDNS(query []byte) []byte {
	if len(query) < 2 {
		return nil
	}
	id := binary.BigEndian.Uint16(query[:2])
	if len(query) < dnsHeaderLength {
		return formErrResponse(id, 0, nil)
	}
	queryFlags := binary.BigEndian.Uint16(query[2:4])
	if queryFlags&0x8000 != 0 {
		return nil
	}
	opcode := (queryFlags >> 11) & 0x0f
	if opcode != 0 || binary.BigEndian.Uint16(query[4:6]) != 1 {
		return formErrResponse(id, queryFlags, nil)
	}
	name, qtype, qclass, questionEnd, ok := parseDNSQuestion(query)
	if !ok {
		return formErrResponse(id, queryFlags, nil)
	}
	question := query[dnsHeaderLength:questionEnd]
	if qclass != dnsClassIN {
		return responseWithRcode(id, queryFlags, dnsRcodeRefused, question, 0, nil)
	}
	if name != s.hostname {
		return responseWithRcode(id, queryFlags, dnsRcodeRefused, question, 0, nil)
	}
	if qtype == dnsTypeA {
		answer := append([]byte{0xc0, 0x0c, 0, dnsTypeA, 0, dnsClassIN, 0, 0, 0, dnsRecordTTL, 0, 4}, 127, 0, 0, 1)
		return responseWithRcode(id, queryFlags, dnsRcodeNoError, question, 1, answer)
	}
	return responseWithRcode(id, queryFlags, dnsRcodeNoError, question, 0, nil)
}

func parseDNSQuestion(query []byte) (string, uint16, uint16, int, bool) {
	offset := dnsHeaderLength
	var labels []string
	totalLength := 0
	for {
		if offset >= len(query) {
			return "", 0, 0, 0, false
		}
		length := int(query[offset])
		offset++
		if length == 0 {
			break
		}
		if length&0xc0 != 0 || length > 63 || offset+length > len(query) {
			return "", 0, 0, 0, false
		}
		totalLength += length + 1
		if totalLength > 253 {
			return "", 0, 0, 0, false
		}
		label := query[offset : offset+length]
		for _, character := range label {
			if character == 0 {
				return "", 0, 0, 0, false
			}
		}
		labels = append(labels, strings.ToLower(string(label)))
		offset += length
	}
	if offset+4 > len(query) {
		return "", 0, 0, 0, false
	}
	qtype := binary.BigEndian.Uint16(query[offset : offset+2])
	qclass := binary.BigEndian.Uint16(query[offset+2 : offset+4])
	offset += 4
	return strings.Join(labels, "."), qtype, qclass, offset, true
}

func formErrResponse(id, queryFlags uint16, question []byte) []byte {
	return responseWithRcode(id, queryFlags, dnsRcodeFormErr, question, 0, nil)
}

func responseWithRcode(
	id, queryFlags uint16,
	rcode int,
	question []byte,
	answerCount int,
	answer []byte) []byte {
	flags := uint16(0x8000) | (queryFlags & 0x0100) | uint16(rcode)
	if rcode == dnsRcodeNoError {
		flags |= 0x0400
	}
	response := make([]byte, dnsHeaderLength, dnsHeaderLength+len(question)+len(answer))
	binary.BigEndian.PutUint16(response[0:2], id)
	binary.BigEndian.PutUint16(response[2:4], flags)
	if len(question) > 0 {
		binary.BigEndian.PutUint16(response[4:6], 1)
		response = append(response, question...)
	}
	binary.BigEndian.PutUint16(response[6:8], uint16(answerCount))
	response = append(response, answer...)
	return response
}
