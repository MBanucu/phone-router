package registrar

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"

	"github.com/MBanucu/phone-router/agent/config"
)

const registerPath = "/api/register"

// Client declares service names through a local registrar API instance.
type Client struct {
	endpoint string
	hostname string
	apiKey   config.Token
	client   *http.Client
}

type clientRegisterWire struct {
	Name   string `json:"name"`
	Origin string `json:"origin"`
}

// NewClient validates the loopback registrar API listen address, registrar
// hostname and bearer key for a redirect-free client.
func NewClient(apiListen, hostname string, apiKey config.Token) (*Client, error) {
	normalizedListen, err := config.NormalizeRegistrarListen(apiListen, "registrar apiListen")
	if err != nil {
		return nil, err
	}
	normalizedHost, err := config.NormalizeHostname(hostname)
	if err != nil {
		return nil, fmt.Errorf("registrar hostname: %w", err)
	}
	if err := apiKey.Validate(); err != nil {
		return nil, fmt.Errorf("registrar apiKey: %w", err)
	}
	client := &http.Client{
		Timeout: defaultDeclareTimeout,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
	return &Client{
		endpoint: "http://" + normalizedListen + registerPath,
		hostname: normalizedHost,
		apiKey:   apiKey,
		client:   client,
	}, nil
}

// Register asks the local virtual registrar to declare name mapping to origin.
// The registrar forwards the declaration to the directory with the default
// one-year lease.
func (c *Client) Register(ctx context.Context, name, origin string) (Declaration, error) {
	normalizedName, err := config.NormalizeHostname(name)
	if err != nil {
		return Declaration{}, fmt.Errorf("registrar register name: %w", err)
	}
	normalizedOrigin, err := config.NormalizeOrigin(origin)
	if err != nil {
		return Declaration{}, fmt.Errorf("registrar register origin: %w", err)
	}
	payload, err := json.Marshal(clientRegisterWire{Name: normalizedName, Origin: normalizedOrigin})
	if err != nil {
		return Declaration{}, fmt.Errorf("encode registrar register: %w", err)
	}
	request, err := http.NewRequestWithContext(
		ctx, http.MethodPost, c.endpoint, bytes.NewReader(payload))
	if err != nil {
		return Declaration{}, fmt.Errorf("build registrar register: %w", err)
	}
	request.Host = c.hostname
	request.Header.Set("Authorization", "Bearer "+string(c.apiKey))
	request.Header.Set("Content-Type", "application/json")
	response, err := c.client.Do(request)
	if err != nil {
		return Declaration{}, fmt.Errorf("registrar register: %w", err)
	}
	defer response.Body.Close()
	body, readErr := io.ReadAll(io.LimitReader(response.Body, maxPublishResponse+1))
	if readErr != nil {
		return Declaration{}, fmt.Errorf("read registrar register response: %w", readErr)
	}
	if response.StatusCode != http.StatusCreated {
		return Declaration{}, fmt.Errorf("registrar register failed: HTTP %d", response.StatusCode)
	}
	if len(body) > maxPublishResponse {
		return Declaration{}, fmt.Errorf("registrar register response too large")
	}
	return parseClientDeclaration(body, normalizedName, normalizedOrigin)
}

func parseClientDeclaration(
	body []byte,
	expectedName, expectedOrigin string) (Declaration, error) {
	var wire publishDeclarationWire
	if err := decodeStrictJSON(body, &wire); err != nil {
		return Declaration{}, fmt.Errorf("registrar register: malformed response")
	}
	if wire.Name == nil || wire.Origin == nil || wire.Generation == nil || wire.ExpiresAt == nil {
		return Declaration{}, fmt.Errorf("registrar register: missing response fields")
	}
	if *wire.Name != expectedName || *wire.Origin != expectedOrigin ||
		*wire.Generation < 1 || *wire.ExpiresAt <= 0 {
		return Declaration{}, fmt.Errorf("registrar register: mismatched response")
	}
	return Declaration{
		Name:       *wire.Name,
		Origin:     *wire.Origin,
		Generation: *wire.Generation,
		ExpiresAt:  *wire.ExpiresAt,
	}, nil
}
