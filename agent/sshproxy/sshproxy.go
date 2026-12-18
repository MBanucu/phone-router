// Package sshproxy carries an SSH ProxyCommand stream over a resolved TCP
// candidate without invoking an external nc or socat binary.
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

// DefaultDialTimeout bounds the connection to the chosen candidate.
const DefaultDialTimeout = 5 * time.Second

// Dial connects to one validated direct TCP candidate.
func Dial(ctx context.Context, candidate resolve.Candidate, timeout time.Duration) (net.Conn, error) {
	if timeout <= 0 {
		return nil, errors.New("dial timeout must be positive")
	}
	address, err := candidate.TCPAddress()
	if err != nil {
		return nil, fmt.Errorf("candidate address: %w", err)
	}
	dialer := &net.Dialer{Timeout: timeout}
	connection, err := dialer.DialContext(ctx, "tcp", address)
	if err != nil {
		return nil, fmt.Errorf("dial %s: %w", address, err)
	}
	return connection, nil
}

// Pipe copies stdin to the candidate and candidate output to stdout until the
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
