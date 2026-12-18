package resolve

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

const (
	// DefaultTimeout bounds every resolve request including body reads.
	DefaultTimeout = 5 * time.Second

	maxResponseBytes = 1 << 20
)

var (
	// ErrNotFound reports a 404 from the directory.
	ErrNotFound = errors.New("not found")
	// ErrUnreachable reports network failures, timeouts and unexpected statuses.
	ErrUnreachable = errors.New("directory unreachable")
	// ErrAuth reports a rejected bearer token (401 or 403).
	ErrAuth = errors.New("authentication failed")
)

// Client looks up services on one directory with a bounded HTTP timeout.
type Client struct {
	directory  *url.URL
	token      string
	httpClient *http.Client
}

// NewClient validates the directory origin and builds a lookup client.
func NewClient(directoryURL, token string, timeout time.Duration) (*Client, error) {
	directory, err := url.Parse(directoryURL)
	if err != nil {
		return nil, fmt.Errorf("parse directory URL: %w", err)
	}
	if (directory.Scheme != "http" && directory.Scheme != "https") || directory.Host == "" {
		return nil, errors.New("directory URL must be an http(s) origin with a host")
	}
	if token == "" {
		return nil, errors.New("directory token is required")
	}
	if timeout <= 0 {
		return nil, errors.New("resolve timeout must be positive")
	}
	return &Client{
		directory: directory,
		token:     token,
		httpClient: &http.Client{
			Timeout: timeout,
			CheckRedirect: func(*http.Request, []*http.Request) error {
				return http.ErrUseLastResponse
			},
		},
	}, nil
}

// Lookup fetches GET /_resolve/<service> and validates the JSON answer.
func (c *Client) Lookup(service string) (Lookup, error) {
	return c.LookupContext(context.Background(), service)
}

// LookupContext fetches GET /_resolve/<service> with cancellation tied to ctx.
func (c *Client) LookupContext(ctx context.Context, service string) (Lookup, error) {
	if err := config.ValidateServiceName(service); err != nil {
		return Lookup{}, fmt.Errorf("invalid service: %w", err)
	}
	target := *c.directory
	target.Path = "/_resolve/" + service
	target.RawPath = ""
	target.RawQuery = ""
	target.Fragment = ""
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, target.String(), nil)
	if err != nil {
		return Lookup{}, fmt.Errorf("build resolve request: %w", err)
	}
	request.Header.Set("Authorization", "Bearer "+c.token)
	request.Header.Set("Accept", "application/json")
	response, err := c.httpClient.Do(request)
	if err != nil {
		return Lookup{}, fmt.Errorf("%w: %w", ErrUnreachable, err)
	}
	defer response.Body.Close()
	if err := statusError(response.StatusCode); err != nil {
		return Lookup{}, err
	}
	body, err := readLimited(response.Body, maxResponseBytes)
	if err != nil {
		return Lookup{}, fmt.Errorf("read directory response: %w", err)
	}
	return decodeLookup(body, service)
}

func statusError(status int) error {
	switch status {
	case http.StatusOK:
		return nil
	case http.StatusNotFound:
		return fmt.Errorf("%w: service", ErrNotFound)
	case http.StatusUnauthorized, http.StatusForbidden:
		return fmt.Errorf("%w (HTTP %d)", ErrAuth, status)
	default:
		return fmt.Errorf("%w (HTTP %d)", ErrUnreachable, status)
	}
}

func readLimited(reader io.Reader, limit int64) ([]byte, error) {
	data, err := io.ReadAll(io.LimitReader(reader, limit+1))
	if err != nil {
		return nil, err
	}
	if int64(len(data)) > limit {
		return nil, fmt.Errorf("directory response exceeds %d bytes", limit)
	}
	return data, nil
}
