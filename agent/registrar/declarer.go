package registrar

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
)

const (
	publishPath           = "/_publish"
	defaultDeclareTimeout = 5 * time.Second
	maxPublishResponse    = 64 << 10
)

// HTTPDeclarer sends fenced name declarations to the directory's gadget-bearer
// /_publish endpoint.
type HTTPDeclarer struct {
	endpoint string
	token    config.Token
	client   *http.Client
}

type publishRequestWire struct {
	Action     string `json:"action"`
	Name       string `json:"name"`
	Origin     string `json:"origin,omitempty"`
	Generation int64  `json:"generation"`
	TTLSeconds int64  `json:"ttlSeconds,omitempty"`
}

type publishDeclarationWire struct {
	Name       *string `json:"name"`
	Origin     *string `json:"origin"`
	Generation *int64  `json:"generation"`
	ExpiresAt  *int64  `json:"expiresAt"`
}

type publishDeleteWire struct {
	Name    *string `json:"name"`
	Deleted *bool   `json:"deleted"`
}

// NewHTTPDeclarer validates the directory origin and bearer token and builds a
// bounded, redirect-free declarer. A supplied client's timeout/redirect policy
// is tightened fail-closed.
func NewHTTPDeclarer(
	directoryURL string,
	token config.Token,
	client *http.Client) (*HTTPDeclarer, error) {
	normalized, err := config.NormalizeDirectoryURL(directoryURL)
	if err != nil {
		return nil, fmt.Errorf("invalid directoryUrl: %w", err)
	}
	if err := token.Validate(); err != nil {
		return nil, fmt.Errorf("invalid agent token: %w", err)
	}
	if client == nil {
		client = &http.Client{Timeout: defaultDeclareTimeout}
	}
	configured := *client
	if configured.Timeout == 0 {
		configured.Timeout = defaultDeclareTimeout
	}
	configured.CheckRedirect = func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	}
	return &HTTPDeclarer{
		endpoint: strings.TrimRight(normalized, "/") + publishPath,
		token:    token,
		client:   &configured,
	}, nil
}

// Register declares a new directory name mapping to a local loopback origin.
func (d *HTTPDeclarer) Register(
	ctx context.Context,
	request DeclarationRequest) (Declaration, error) {
	response, err := d.post(ctx, publishRequestWire{
		Action:     "register",
		Name:       request.Name,
		Origin:     request.Origin,
		Generation: request.Generation,
		TTLSeconds: request.TTLSeconds,
	})
	if err != nil {
		return Declaration{}, err
	}
	return parseDeclarationResponse(response, request.Name, request.Generation)
}

// Renew refreshes an existing name declaration and doubles as heartbeat.
func (d *HTTPDeclarer) Renew(
	ctx context.Context,
	request DeclarationRequest) (Declaration, error) {
	response, err := d.post(ctx, publishRequestWire{
		Action:     "renew",
		Name:       request.Name,
		Generation: request.Generation,
		TTLSeconds: request.TTLSeconds,
	})
	if err != nil {
		return Declaration{}, err
	}
	return parseDeclarationResponse(response, request.Name, request.Generation)
}

// Delete withdraws a directory name under its generation fence.
func (d *HTTPDeclarer) Delete(ctx context.Context, name string, generation int64) error {
	response, err := d.post(ctx, publishRequestWire{
		Action:     "delete",
		Name:       name,
		Generation: generation,
	})
	if err != nil {
		return err
	}
	var wire publishDeleteWire
	if err := decodeStrictJSON(response, &wire); err != nil {
		return fmt.Errorf("directory publish delete: malformed response")
	}
	if wire.Name == nil || *wire.Name != name || wire.Deleted == nil || !*wire.Deleted {
		return errors.New("directory publish delete: mismatched response")
	}
	return nil
}

func (d *HTTPDeclarer) post(ctx context.Context, payload publishRequestWire) ([]byte, error) {
	body, err := json.Marshal(payload)
	if err != nil {
		return nil, fmt.Errorf("encode directory publish %s: %w", payload.Action, err)
	}
	request, err := http.NewRequestWithContext(
		ctx, http.MethodPost, d.endpoint, bytes.NewReader(body))
	if err != nil {
		return nil, fmt.Errorf("build directory publish %s: %w", payload.Action, err)
	}
	request.Header.Set("Authorization", "Bearer "+string(d.token))
	request.Header.Set("Content-Type", "application/json")
	response, err := d.client.Do(request)
	if err != nil {
		return nil, fmt.Errorf("directory publish %s: %w", payload.Action, err)
	}
	defer response.Body.Close()
	responseBody, readErr := io.ReadAll(io.LimitReader(response.Body, maxPublishResponse+1))
	if readErr != nil {
		return nil, fmt.Errorf("read directory publish %s response: %w", payload.Action, readErr)
	}
	if response.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("directory publish %s failed: HTTP %d", payload.Action, response.StatusCode)
	}
	if len(responseBody) > maxPublishResponse {
		return nil, fmt.Errorf("directory publish %s response too large", payload.Action)
	}
	return responseBody, nil
}

func parseDeclarationResponse(
	response []byte,
	expectedName string,
	expectedGeneration int64) (Declaration, error) {
	var wire publishDeclarationWire
	if err := decodeStrictJSON(response, &wire); err != nil {
		return Declaration{}, errors.New("directory publish: malformed response")
	}
	if wire.Name == nil || wire.Origin == nil || wire.Generation == nil || wire.ExpiresAt == nil {
		return Declaration{}, errors.New("directory publish: missing response fields")
	}
	if *wire.Name != expectedName || *wire.Generation != expectedGeneration ||
		*wire.Origin == "" || *wire.ExpiresAt <= 0 {
		return Declaration{}, errors.New("directory publish: mismatched response")
	}
	return Declaration{
		Name:       *wire.Name,
		Origin:     *wire.Origin,
		Generation: *wire.Generation,
		ExpiresAt:  *wire.ExpiresAt,
	}, nil
}
