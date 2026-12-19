package tunnel

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"time"

	"github.com/MBanucu/phone-router/agent/backoff"
	"github.com/MBanucu/phone-router/agent/config"
)

var localProbeClient = &http.Client{
	CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	},
}

// ProbeLocalUpstream checks that the local service answers with a status below
// 500 before its tunnel endpoint is registered with the directory.
func ProbeLocalUpstream(ctx context.Context, localPort int, timeout time.Duration) error {
	if err := validateLocalPort(localPort); err != nil {
		return err
	}
	if timeout <= 0 {
		return fmt.Errorf("probe timeout must be positive: %s", timeout)
	}
	probeCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	request, err := http.NewRequestWithContext(
		probeCtx, http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/", localPort), nil)
	if err != nil {
		return fmt.Errorf("build local upstream probe: %w", err)
	}
	response, err := localProbeClient.Do(request)
	if err != nil {
		return fmt.Errorf("probe local upstream on port %d: %w", localPort, err)
	}
	defer response.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(response.Body, 4096))
	if response.StatusCode >= 500 {
		return fmt.Errorf("local upstream returned HTTP %d", response.StatusCode)
	}
	return nil
}

// ProbeLocalTCPUpstream checks that a raw TCP local service accepts a
// connection before its tunnel endpoint is registered.
func ProbeLocalTCPUpstream(ctx context.Context, localPort int, timeout time.Duration) error {
	if err := validateLocalPort(localPort); err != nil {
		return err
	}
	if timeout <= 0 {
		return fmt.Errorf("probe timeout must be positive: %s", timeout)
	}
	probeCtx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	dialer := &net.Dialer{}
	connection, err := dialer.DialContext(
		probeCtx, "tcp", fmt.Sprintf("127.0.0.1:%d", localPort))
	if err != nil {
		return fmt.Errorf("probe local TCP upstream on port %d: %w", localPort, err)
	}
	return connection.Close()
}

func verifyLocalUpstream(ctx context.Context, service config.Service, options Options) error {
	probe := options.LocalProbe
	if probe == nil {
		if service.EffectiveProtocol() == config.ProtocolTCP {
			probe = func(ctx context.Context, port int) error {
				return ProbeLocalTCPUpstream(ctx, port, options.ProbeTimeout)
			}
		} else {
			probe = func(ctx context.Context, port int) error {
				return ProbeLocalUpstream(ctx, port, options.ProbeTimeout)
			}
		}
	}
	var lastError error
	for attempt := 0; attempt < options.ProbeAttempts; attempt++ {
		if attempt > 0 {
			if err := backoff.Wait(ctx, options.ProbeRetryDelay); err != nil {
				return err
			}
		}
		if err := probe(ctx, service.LocalPort); err == nil {
			return nil
		} else {
			lastError = err
		}
	}
	if lastError == nil {
		return fmt.Errorf("local upstream on port %d is unhealthy", service.LocalPort)
	}
	return lastError
}
