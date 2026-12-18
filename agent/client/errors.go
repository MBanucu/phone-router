package client

import (
	"errors"
	"fmt"
)

// ProtocolError is a terminal failure caused by a malformed or unexpected frame.
type ProtocolError struct {
	Reason string
}

func (e *ProtocolError) Error() string {
	return "agent protocol error: " + e.Reason
}

// ServerError is a terminal error frame sent by the directory.
type ServerError struct {
	Code   string
	Reason string
}

func (e *ServerError) Error() string {
	return fmt.Sprintf("agent server error %s: %s", e.Code, e.Reason)
}

// CloseError is a terminal policy or protocol close sent by the directory.
type CloseError struct {
	Code   int
	Reason string
}

func (e *CloseError) Error() string {
	if e.Reason == "" {
		return fmt.Sprintf("agent connection closed with code %d", e.Code)
	}
	return fmt.Sprintf("agent connection closed with code %d: %s", e.Code, e.Reason)
}

// AdmissionError is a terminal manifest refusal returned by the directory.
type AdmissionError struct {
	Service string
	Reason  string
}

func (e *AdmissionError) Error() string {
	return fmt.Sprintf("admission refused for service %s: %s", e.Service, e.Reason)
}

// HandshakeError is a terminal HTTP rejection before the WebSocket handshake.
type HandshakeError struct {
	StatusCode int
	Status     string
}

func (e *HandshakeError) Error() string {
	status := e.Status
	if status == "" {
		status = fmt.Sprintf("%d", e.StatusCode)
	}
	return "agent handshake rejected: " + status
}

func isTerminal(err error) bool {
	var protocolErr *ProtocolError
	var serverErr *ServerError
	var closeErr *CloseError
	var admissionErr *AdmissionError
	var handshakeErr *HandshakeError
	return errors.As(err, &protocolErr) ||
		errors.As(err, &serverErr) ||
		errors.As(err, &closeErr) ||
		errors.As(err, &admissionErr) ||
		errors.As(err, &handshakeErr)
}
