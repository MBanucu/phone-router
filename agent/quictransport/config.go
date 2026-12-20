// Package quictransport holds the shared QUIC v1/TLS 1.3 transport settings
// for the data plane (decision 0168).
package quictransport

import (
	"fmt"
	"time"

	"github.com/quic-go/quic-go"
)

const (
	// ALPN is the only accepted application protocol for the QUIC data plane.
	ALPN = "phone-router-quic/1"
	// DefaultIdleTimeout is the default QUIC idle timeout.
	DefaultIdleTimeout = 30 * time.Second
	// MinIdleTimeout and MaxIdleTimeout bound the configurable idle timeout.
	MinIdleTimeout = 5 * time.Second
	MaxIdleTimeout = 300 * time.Second
	// MaxIncomingStreams caps concurrent bidirectional streams per connection.
	MaxIncomingStreams = 64
)

// Config validates the idle timeout and builds the shared QUIC v1 data-plane
// configuration with 0-RTT, datagrams and unidirectional streams disabled.
func Config(idleTimeout time.Duration) (*quic.Config, error) {
	resolved := idleTimeout
	if resolved == 0 {
		resolved = DefaultIdleTimeout
	}
	if resolved < MinIdleTimeout || resolved > MaxIdleTimeout {
		return nil, fmt.Errorf(
			"quic idle timeout %v must be between %v and %v",
			idleTimeout, MinIdleTimeout, MaxIdleTimeout)
	}
	return &quic.Config{
		Versions:              []quic.Version{quic.Version1},
		MaxIdleTimeout:        resolved,
		MaxIncomingStreams:    MaxIncomingStreams,
		MaxIncomingUniStreams: -1,
		Allow0RTT:             false,
	}, nil
}
