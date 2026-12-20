// Package sshproxy carries an SSH ProxyCommand stream over a resolved TCP
// target without invoking an external nc or socat binary.
package sshproxy

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"time"

	"github.com/MBanucu/phone-router/agent/resolve"
)

// DefaultDialTimeout bounds the connection to the chosen target.
const DefaultDialTimeout = 5 * time.Second

// Target is one validated TCP path that can carry an SSH stream.
type Target struct {
	Kind      string
	Address   string
	ExpiresAt int64
}

// Dial connects to one validated TCP target.
func Dial(ctx context.Context, target Target, timeout time.Duration) (net.Conn, error) {
	if timeout <= 0 {
		return nil, errors.New("dial timeout must be positive")
	}
	address, err := targetDialAddress(target)
	if err != nil {
		return nil, err
	}
	dialer := &net.Dialer{Timeout: timeout}
	connection, err := dialer.DialContext(ctx, "tcp", address)
	if err != nil {
		return nil, fmt.Errorf("dial %s: %w", address, err)
	}
	return connection, nil
}

func targetDialAddress(target Target) (string, error) {
	if target.Kind == "" {
		return "", errors.New("target kind is required")
	}
	if target.Kind != endpointKind && !resolve.IsTCPCandidateKind(target.Kind) {
		return "", fmt.Errorf("target kind %q is not a TCP candidate", target.Kind)
	}
	address, err := resolve.ParseTCPEndpoint(target.Address)
	if err != nil {
		return "", fmt.Errorf("%s target address: %w", target.Kind, err)
	}
	return address, nil
}

// Pipe copies stdin to the target and target output to stdout until the
// remote side closes. Stdin EOF half-closes the write side so the remote
// command can finish and flush its response.
func Pipe(ctx context.Context, connection net.Conn, stdin io.Reader, stdout io.Writer) error {
	toServer := make(chan error, 1)
	go func() {
		_, err := io.Copy(connection, stdin)
		if err == nil {
			err = finishStdin(connection)
		}
		toServer <- normalizeStreamError(err)
	}()
	fromServer := make(chan error, 1)
	go func() {
		_, err := io.Copy(stdout, connection)
		fromServer <- normalizeStreamError(err)
	}()

	select {
	case err := <-fromServer:
		connection.Close()
		return err
	case err := <-toServer:
		if err != nil {
			connection.Close()
			return err
		}
	case <-ctx.Done():
		connection.Close()
		return ctx.Err()
	}
	select {
	case err := <-fromServer:
		connection.Close()
		return err
	case <-ctx.Done():
		connection.Close()
		return ctx.Err()
	}
}

func finishStdin(connection net.Conn) error {
	if halfCloser, ok := connection.(interface{ CloseWrite() error }); ok {
		return halfCloser.CloseWrite()
	}
	return connection.Close()
}

func normalizeStreamError(err error) error {
	if errors.Is(err, io.EOF) || errors.Is(err, net.ErrClosed) {
		return nil
	}
	return err
}
