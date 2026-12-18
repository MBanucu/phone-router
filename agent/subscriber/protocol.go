package subscriber

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/resolve"
)

const (
	// EventEndpointChanged announces a newer endpoint generation.
	EventEndpointChanged = "endpoint.changed"
	// EventEndpointRetired announces retirement of an old endpoint.
	EventEndpointRetired = "endpoint.retired"
	// EventCandidatesChanged announces candidate updates for a generation.
	EventCandidatesChanged = "candidates.changed"

	maxFrameFieldBytes = 4096
)

// ProtocolError is a terminal failure caused by a malformed or unexpected frame.
type ProtocolError struct {
	Reason string
}

func (e *ProtocolError) Error() string {
	return "subscriber protocol error: " + e.Reason
}

// ServerError is a terminal error frame sent by the directory.
type ServerError struct {
	Code   string
	Reason string
}

func (e *ServerError) Error() string {
	return fmt.Sprintf("subscriber server error %s: %s", e.Code, e.Reason)
}

// CloseError is a terminal policy or protocol close sent by the directory.
type CloseError struct {
	Code   int
	Reason string
}

func (e *CloseError) Error() string {
	if e.Reason == "" {
		return fmt.Sprintf("subscriber connection closed with code %d", e.Code)
	}
	return fmt.Sprintf("subscriber connection closed with code %d: %s", e.Code, e.Reason)
}

// HandshakeError is a terminal HTTP rejection before the events WebSocket handshake.
type HandshakeError struct {
	StatusCode int
	Status     string
}

func (e *HandshakeError) Error() string {
	status := e.Status
	if status == "" {
		status = fmt.Sprintf("%d", e.StatusCode)
	}
	return "subscriber handshake rejected: " + status
}

func isTerminal(err error) bool {
	var protocolErr *ProtocolError
	var serverErr *ServerError
	var closeErr *CloseError
	var handshakeErr *HandshakeError
	var cacheErr *CacheError
	return errors.As(err, &protocolErr) ||
		errors.As(err, &serverErr) ||
		errors.As(err, &closeErr) ||
		errors.As(err, &handshakeErr) ||
		errors.As(err, &cacheErr) ||
		errors.Is(err, resolve.ErrAuth)
}

// Event is one endpoint event frame from /_events.
type Event struct {
	Type               string
	Service            string
	Generation         int64
	Endpoint           string
	Provider           string
	IssuedAt           int64
	ExpiresAt          int64
	Health             string
	Fallback           string
	Candidates         []resolve.Candidate
	Seq                int64
	Reason             string
	HandoverID         string
	AckRequired        bool
	AckDeadline        int64
	MissingSubscribers []string
}

func (e Event) lookup() resolve.Lookup {
	return resolve.Lookup{
		Service:    e.Service,
		Provider:   e.Provider,
		Endpoint:   e.Endpoint,
		Generation: e.Generation,
		IssuedAt:   e.IssuedAt,
		ExpiresAt:  e.ExpiresAt,
		Health:     e.Health,
		Fallback:   e.Fallback,
		Candidates: append([]resolve.Candidate{}, e.Candidates...),
	}
}

// SnapshotService is one service entry in a snapshot frame.
type SnapshotService struct {
	Service    string
	Generation int64
	Resync     bool
	Endpoint   string
	Provider   string
	IssuedAt   int64
	ExpiresAt  int64
	Health     string
	Fallback   string
	Candidates []resolve.Candidate
}

func (s SnapshotService) lookup() resolve.Lookup {
	return resolve.Lookup{
		Service:    s.Service,
		Provider:   s.Provider,
		Endpoint:   s.Endpoint,
		Generation: s.Generation,
		IssuedAt:   s.IssuedAt,
		ExpiresAt:  s.ExpiresAt,
		Health:     s.Health,
		Fallback:   s.Fallback,
		Candidates: append([]resolve.Candidate{}, s.Candidates...),
	}
}

type parsedFrame struct {
	Type     string
	Services []string
	Snapshot []SnapshotService
	Event    *Event
}

type probeFrame struct {
	Type *string `json:"type"`
}

type subscribedWire struct {
	Type     *string   `json:"type"`
	Services *[]string `json:"services"`
}

type snapshotWire struct {
	Type     *string                `json:"type"`
	Services *[]snapshotServiceWire `json:"services"`
}

type snapshotServiceWire struct {
	Service    *string              `json:"service"`
	Generation *int64               `json:"generation"`
	Resync     *bool                `json:"resync"`
	Endpoint   *string              `json:"endpoint"`
	Provider   *string              `json:"provider"`
	IssuedAt   *int64               `json:"issuedAt"`
	ExpiresAt  *int64               `json:"expiresAt"`
	Health     *string              `json:"health"`
	Fallback   *string              `json:"fallback"`
	Candidates *[]resolve.Candidate `json:"candidates"`
}

type eventWire struct {
	Type               *string              `json:"type"`
	Service            *string              `json:"service"`
	Generation         *int64               `json:"generation"`
	Endpoint           *string              `json:"endpoint"`
	Provider           *string              `json:"provider"`
	IssuedAt           *int64               `json:"issuedAt"`
	ExpiresAt          *int64               `json:"expiresAt"`
	Health             *string              `json:"health"`
	Fallback           *string              `json:"fallback"`
	Candidates         *[]resolve.Candidate `json:"candidates"`
	Seq                *int64               `json:"seq"`
	Reason             *string              `json:"reason"`
	HandoverID         *string              `json:"handoverId"`
	AckRequired        *bool                `json:"ackRequired"`
	AckDeadline        *int64               `json:"ackDeadline"`
	MissingSubscribers []string             `json:"missingSubscribers"`
}

type errorFrameWire struct {
	Type   *string `json:"type"`
	Code   *string `json:"code"`
	Reason *string `json:"reason"`
}

func parseServerFrame(data []byte) (parsedFrame, error) {
	var probe probeFrame
	if err := json.Unmarshal(data, &probe); err != nil {
		return parsedFrame{}, &ProtocolError{Reason: "malformed server frame"}
	}
	if probe.Type == nil || strings.TrimSpace(*probe.Type) == "" {
		return parsedFrame{}, &ProtocolError{Reason: "malformed server frame: missing type"}
	}
	switch *probe.Type {
	case "error":
		serverErr, err := parseErrorFrame(data)
		if err != nil {
			return parsedFrame{}, err
		}
		return parsedFrame{}, serverErr
	case "subscribed":
		services, err := parseSubscribedFrame(data)
		if err != nil {
			return parsedFrame{}, err
		}
		return parsedFrame{Type: "subscribed", Services: services}, nil
	case "snapshot":
		services, err := parseSnapshotFrame(data)
		if err != nil {
			return parsedFrame{}, err
		}
		return parsedFrame{Type: "snapshot", Snapshot: services}, nil
	case EventEndpointChanged, EventEndpointRetired, EventCandidatesChanged:
		event, err := parseEventFrame(data)
		if err != nil {
			return parsedFrame{}, err
		}
		return parsedFrame{Type: event.Type, Event: &event}, nil
	default:
		return parsedFrame{}, &ProtocolError{
			Reason: fmt.Sprintf("unexpected server frame type %q", *probe.Type),
		}
	}
}

func parseErrorFrame(data []byte) (*ServerError, error) {
	var wire errorFrameWire
	if err := decodeStrict(data, &wire); err != nil {
		return nil, &ProtocolError{Reason: "malformed error frame"}
	}
	if wire.Type == nil || *wire.Type != "error" {
		return nil, &ProtocolError{Reason: "malformed error frame: missing type"}
	}
	code, err := requireText(wire.Code, "error code")
	if err != nil {
		return nil, &ProtocolError{Reason: "malformed error frame: " + err.Error()}
	}
	reason, err := requireText(wire.Reason, "error reason")
	if err != nil {
		return nil, &ProtocolError{Reason: "malformed error frame: " + err.Error()}
	}
	return &ServerError{Code: code, Reason: reason}, nil
}

func parseSubscribedFrame(data []byte) ([]string, error) {
	var wire subscribedWire
	if err := decodeStrict(data, &wire); err != nil {
		return nil, &ProtocolError{Reason: "malformed subscribed frame"}
	}
	if wire.Type == nil || *wire.Type != "subscribed" {
		return nil, &ProtocolError{Reason: "malformed subscribed frame: missing type"}
	}
	if wire.Services == nil || len(*wire.Services) == 0 {
		return nil, &ProtocolError{Reason: "malformed subscribed frame: services required"}
	}
	seen := make(map[string]bool, len(*wire.Services))
	services := make([]string, 0, len(*wire.Services))
	for _, service := range *wire.Services {
		if err := config.ValidateServiceName(service); err != nil {
			return nil, &ProtocolError{Reason: "malformed subscribed frame: invalid service"}
		}
		if seen[service] {
			return nil, &ProtocolError{Reason: "malformed subscribed frame: duplicate service"}
		}
		seen[service] = true
		services = append(services, service)
	}
	return services, nil
}

func parseSnapshotFrame(data []byte) ([]SnapshotService, error) {
	var wire snapshotWire
	if err := decodeStrict(data, &wire); err != nil {
		return nil, &ProtocolError{Reason: "malformed snapshot frame"}
	}
	if wire.Type == nil || *wire.Type != "snapshot" {
		return nil, &ProtocolError{Reason: "malformed snapshot frame: missing type"}
	}
	if wire.Services == nil || len(*wire.Services) == 0 {
		return nil, &ProtocolError{Reason: "malformed snapshot frame: services required"}
	}
	services := make([]SnapshotService, 0, len(*wire.Services))
	seen := make(map[string]bool, len(*wire.Services))
	for _, entry := range *wire.Services {
		service, err := parseSnapshotService(entry)
		if err != nil {
			return nil, err
		}
		if seen[service.Service] {
			return nil, &ProtocolError{Reason: "malformed snapshot frame: duplicate service"}
		}
		seen[service.Service] = true
		services = append(services, service)
	}
	return services, nil
}

func parseSnapshotService(wire snapshotServiceWire) (SnapshotService, error) {
	service, err := requireText(wire.Service, "snapshot service")
	if err != nil {
		return SnapshotService{}, &ProtocolError{Reason: "malformed snapshot entry: " + err.Error()}
	}
	if err := config.ValidateServiceName(service); err != nil {
		return SnapshotService{}, &ProtocolError{Reason: "malformed snapshot entry: invalid service"}
	}
	if wire.Generation == nil || *wire.Generation < 0 {
		return SnapshotService{}, &ProtocolError{
			Reason: "malformed snapshot entry: generation must not be negative",
		}
	}
	entry := SnapshotService{
		Service:    service,
		Generation: *wire.Generation,
		Resync:     wire.Resync != nil && *wire.Resync,
	}
	if entry.Generation == 0 {
		if wire.Endpoint != nil || wire.Provider != nil || wire.IssuedAt != nil ||
			wire.ExpiresAt != nil || wire.Health != nil || wire.Fallback != nil ||
			wire.Candidates != nil {
			return SnapshotService{}, &ProtocolError{
				Reason: "malformed snapshot entry: absent service must not carry endpoint fields",
			}
		}
		return entry, nil
	}
	lookup, err := lookupFromFields(
		service,
		wire.Provider,
		wire.Endpoint,
		wire.IssuedAt,
		wire.ExpiresAt,
		wire.Health,
		wire.Fallback,
		wire.Candidates,
		entry.Generation)
	if err != nil {
		return SnapshotService{}, &ProtocolError{Reason: "malformed snapshot entry: " + err.Error()}
	}
	entry.Provider = lookup.Provider
	entry.Endpoint = lookup.Endpoint
	entry.IssuedAt = lookup.IssuedAt
	entry.ExpiresAt = lookup.ExpiresAt
	entry.Health = lookup.Health
	entry.Fallback = lookup.Fallback
	entry.Candidates = lookup.Candidates
	return entry, nil
}

func parseEventFrame(data []byte) (Event, error) {
	var wire eventWire
	if err := decodeStrict(data, &wire); err != nil {
		return Event{}, &ProtocolError{Reason: "malformed event frame"}
	}
	frameType, err := requireText(wire.Type, "event type")
	if err != nil {
		return Event{}, &ProtocolError{Reason: "malformed event frame: " + err.Error()}
	}
	if frameType != EventEndpointChanged &&
		frameType != EventEndpointRetired &&
		frameType != EventCandidatesChanged {
		return Event{}, &ProtocolError{Reason: "unsupported event type"}
	}
	service, err := requireText(wire.Service, "event service")
	if err != nil {
		return Event{}, &ProtocolError{Reason: "malformed event frame: " + err.Error()}
	}
	if err := config.ValidateServiceName(service); err != nil {
		return Event{}, &ProtocolError{Reason: "malformed event frame: invalid service"}
	}
	if wire.Generation == nil || *wire.Generation < 1 {
		return Event{}, &ProtocolError{
			Reason: "malformed event frame: generation must be at least 1",
		}
	}
	if wire.Seq == nil || *wire.Seq < 1 {
		return Event{}, &ProtocolError{Reason: "malformed event frame: seq must be at least 1"}
	}
	lookup, err := lookupFromFields(
		service,
		wire.Provider,
		wire.Endpoint,
		wire.IssuedAt,
		wire.ExpiresAt,
		wire.Health,
		wire.Fallback,
		wire.Candidates,
		*wire.Generation)
	if err != nil {
		return Event{}, &ProtocolError{Reason: "malformed event frame: " + err.Error()}
	}
	event := Event{
		Type:       frameType,
		Service:    service,
		Generation: *wire.Generation,
		Endpoint:   lookup.Endpoint,
		Provider:   lookup.Provider,
		IssuedAt:   lookup.IssuedAt,
		ExpiresAt:  lookup.ExpiresAt,
		Health:     lookup.Health,
		Fallback:   lookup.Fallback,
		Candidates: lookup.Candidates,
		Seq:        *wire.Seq,
	}
	handoverPresent := wire.HandoverID != nil || wire.Reason != nil ||
		wire.AckRequired != nil || wire.AckDeadline != nil
	if handoverPresent {
		handoverID, err := requireText(wire.HandoverID, "handoverId")
		if err != nil {
			return Event{}, &ProtocolError{Reason: "malformed event frame: " + err.Error()}
		}
		reason, err := requireText(wire.Reason, "reason")
		if err != nil {
			return Event{}, &ProtocolError{Reason: "malformed event frame: " + err.Error()}
		}
		if wire.AckRequired == nil || wire.AckDeadline == nil || *wire.AckDeadline < 0 {
			return Event{}, &ProtocolError{
				Reason: "malformed event frame: handover requires ackRequired and ackDeadline",
			}
		}
		event.HandoverID = handoverID
		event.Reason = reason
		event.AckRequired = *wire.AckRequired
		event.AckDeadline = *wire.AckDeadline
	}
	for _, missing := range wire.MissingSubscribers {
		if _, err := requireText(&missing, "missingSubscriber"); err != nil {
			return Event{}, &ProtocolError{Reason: "malformed event frame: " + err.Error()}
		}
	}
	event.MissingSubscribers = append([]string{}, wire.MissingSubscribers...)
	return event, nil
}

func lookupFromFields(
	service string,
	provider *string,
	endpoint *string,
	issuedAt *int64,
	expiresAt *int64,
	health *string,
	fallback *string,
	candidates *[]resolve.Candidate,
	generation int64) (resolve.Lookup, error) {
	providerValue, err := requireText(provider, "provider")
	if err != nil {
		return resolve.Lookup{}, err
	}
	endpointValue, err := requireText(endpoint, "endpoint")
	if err != nil {
		return resolve.Lookup{}, err
	}
	healthValue, err := requireText(health, "health")
	if err != nil {
		return resolve.Lookup{}, err
	}
	if issuedAt == nil || *issuedAt < 0 {
		return resolve.Lookup{}, errors.New("issuedAt must not be negative")
	}
	if expiresAt == nil || *expiresAt <= 0 {
		return resolve.Lookup{}, errors.New("expiresAt must be positive")
	}
	if candidates == nil {
		return resolve.Lookup{}, errors.New("candidates are required")
	}
	fallbackValue := ""
	if fallback != nil {
		fallbackValue, err = requireText(fallback, "fallback")
		if err != nil {
			return resolve.Lookup{}, err
		}
	}
	lookup := resolve.Lookup{
		Service:    service,
		Provider:   providerValue,
		Endpoint:   endpointValue,
		Generation: generation,
		IssuedAt:   *issuedAt,
		ExpiresAt:  *expiresAt,
		Health:     healthValue,
		Fallback:   fallbackValue,
		Candidates: append([]resolve.Candidate{}, (*candidates)...),
	}
	if err := lookup.Validate(service); err != nil {
		return resolve.Lookup{}, err
	}
	return lookup, nil
}

func encodeSubscribe(services []string, since map[string]int64) ([]byte, error) {
	message := struct {
		Services []string         `json:"services"`
		Since    map[string]int64 `json:"since,omitempty"`
	}{
		Services: services,
		Since:    since,
	}
	payload, err := json.Marshal(message)
	if err != nil {
		return nil, fmt.Errorf("encode subscribe: %w", err)
	}
	return payload, nil
}

func encodeAck(ack Ack) ([]byte, error) {
	payload, err := json.Marshal(ack)
	if err != nil {
		return nil, fmt.Errorf("encode endpoint.ack: %w", err)
	}
	return payload, nil
}

func requireText(value *string, field string) (string, error) {
	if value == nil {
		return "", errors.New(field + " is required")
	}
	trimmed := strings.TrimSpace(*value)
	if trimmed == "" {
		return "", errors.New(field + " must not be blank")
	}
	if len(*value) > maxFrameFieldBytes {
		return "", errors.New(field + " is too long")
	}
	for index := 0; index < len(*value); index++ {
		if (*value)[index] < 0x20 || (*value)[index] == 0x7f {
			return "", errors.New(field + " contains control characters")
		}
	}
	return *value, nil
}

func decodeStrict(data []byte, target any) error {
	decoder := json.NewDecoder(bytes.NewReader(data))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(target); err != nil {
		return err
	}
	var trailing json.RawMessage
	if err := decoder.Decode(&trailing); !errors.Is(err, io.EOF) {
		if err == nil {
			return errors.New("trailing JSON value")
		}
		return err
	}
	return nil
}
