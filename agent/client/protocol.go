package client

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/tunnel"
)

// Lease is the admission lease granted for one service manifest.
type Lease struct {
	LeaseID           string            `json:"leaseId"`
	Generation        int64             `json:"generation"`
	RotateBy          int64             `json:"rotateBy"`
	Providers         []string          `json:"providers,omitempty"`
	Templates         []tunnel.Template `json:"templates,omitempty"`
	DirectoryRotation bool              `json:"directoryRotation,omitempty"`
}

type manifest struct {
	Type        string         `json:"type"`
	Service     string         `json:"service"`
	TunnelOwner string         `json:"tunnelOwner"`
	Prefer      []string       `json:"prefer"`
	Constraints map[string]any `json:"constraints"`
	Upstream    string         `json:"upstream"`
}

type leaseWire struct {
	LeaseID           *string            `json:"leaseId"`
	Generation        *int64             `json:"generation"`
	RotateBy          *int64             `json:"rotateBy"`
	Providers         *[]string          `json:"providers"`
	Templates         *[]tunnel.Template `json:"templates"`
	DirectoryRotation *bool              `json:"directoryRotation"`
}

type admissionWire struct {
	Admitted *bool      `json:"admitted"`
	Lease    *leaseWire `json:"lease"`
	Reason   *string    `json:"reason"`
}

type errorFrameWire struct {
	Type   *string `json:"type"`
	Code   *string `json:"code"`
	Reason *string `json:"reason"`
}

func encodeManifest(service config.Service) ([]byte, error) {
	constraints := map[string]any{}
	upstream := fmt.Sprintf("http://127.0.0.1:%d", service.LocalPort)
	if service.EffectiveProtocol() == config.ProtocolTCP {
		constraints["protocol"] = config.ProtocolTCP
		upstream = fmt.Sprintf("tcp://127.0.0.1:%d", service.LocalPort)
	}
	payload, err := json.Marshal(manifest{
		Type:        "manifest",
		Service:     service.Name,
		TunnelOwner: "supervised",
		Prefer:      []string{service.Provider},
		Constraints: constraints,
		Upstream:    upstream,
	})
	if err != nil {
		return nil, fmt.Errorf("encode manifest for %s: %w", service.Name, err)
	}
	return payload, nil
}

func parseAdmissionFrame(data []byte, service string) (Lease, error) {
	var probe struct {
		Type *string `json:"type"`
	}
	if err := json.Unmarshal(data, &probe); err != nil {
		return Lease{}, &ProtocolError{Reason: fmt.Sprintf("malformed server frame: %v", err)}
	}
	if probe.Type != nil {
		if *probe.Type == "error" {
			serverErr, err := parseErrorFrame(data)
			if err != nil {
				return Lease{}, err
			}
			return Lease{}, serverErr
		}
		return Lease{}, &ProtocolError{Reason: fmt.Sprintf("unexpected message type %q", *probe.Type)}
	}
	return parseAdmissionResponse(data, service)
}

func parseAdmissionResponse(data []byte, service string) (Lease, error) {
	var wire admissionWire
	if err := decodeStrict(data, &wire); err != nil {
		return Lease{}, &ProtocolError{Reason: fmt.Sprintf("malformed admission frame: %v", err)}
	}
	if wire.Admitted == nil {
		return Lease{}, &ProtocolError{Reason: "malformed admission frame: missing admitted"}
	}
	if !*wire.Admitted {
		if wire.Lease != nil {
			return Lease{}, &ProtocolError{Reason: "malformed admission frame: refusal must not include lease"}
		}
		if wire.Reason == nil || strings.TrimSpace(*wire.Reason) == "" {
			return Lease{}, &ProtocolError{Reason: "malformed admission frame: refusal missing reason"}
		}
		return Lease{}, &AdmissionError{Service: service, Reason: *wire.Reason}
	}
	if wire.Reason != nil {
		return Lease{}, &ProtocolError{Reason: "malformed admission frame: admission must not include reason"}
	}
	if wire.Lease == nil {
		return Lease{}, &ProtocolError{Reason: "malformed admission frame: missing lease"}
	}
	return leaseFromWire(*wire.Lease)
}

func leaseFromWire(wire leaseWire) (Lease, error) {
	if wire.LeaseID == nil || !validLeaseID(*wire.LeaseID) {
		return Lease{}, &ProtocolError{Reason: "malformed admission lease: invalid leaseId"}
	}
	if wire.Generation == nil || *wire.Generation < 1 {
		return Lease{}, &ProtocolError{Reason: "malformed admission lease: generation must be at least 1"}
	}
	if wire.RotateBy == nil || *wire.RotateBy < 0 {
		return Lease{}, &ProtocolError{Reason: "malformed admission lease: rotateBy must not be negative"}
	}
	providers := []string{}
	if wire.Providers != nil {
		if len(*wire.Providers) == 0 {
			return Lease{}, &ProtocolError{Reason: "malformed admission lease: providers must not be empty"}
		}
		seen := make(map[string]bool, len(*wire.Providers))
		for _, provider := range *wire.Providers {
			if err := tunnel.ValidateProvider(provider); err != nil {
				return Lease{}, &ProtocolError{Reason: "malformed admission lease: invalid provider"}
			}
			if seen[provider] {
				return Lease{}, &ProtocolError{Reason: "malformed admission lease: duplicate provider"}
			}
			seen[provider] = true
			providers = append(providers, provider)
		}
	}
	templates := []tunnel.Template{}
	if wire.Templates != nil {
		if len(*wire.Templates) == 0 {
			return Lease{}, &ProtocolError{Reason: "malformed admission lease: templates must not be empty"}
		}
		if len(providers) == 0 {
			return Lease{}, &ProtocolError{Reason: "malformed admission lease: templates require providers"}
		}
		for index, template := range *wire.Templates {
			if err := template.Validate(); err != nil {
				return Lease{}, &ProtocolError{Reason: fmt.Sprintf("malformed admission lease: %v", err)}
			}
			if index >= len(providers) || providers[index] != template.Provider {
				return Lease{}, &ProtocolError{Reason: "malformed admission lease: providers must match template order"}
			}
			templates = append(templates, template)
		}
		if len(templates) != len(providers) {
			return Lease{}, &ProtocolError{Reason: "malformed admission lease: providers must match template order"}
		}
	}
	directoryRotation := false
	if wire.DirectoryRotation != nil {
		directoryRotation = *wire.DirectoryRotation
	}
	if directoryRotation && (len(providers) == 0 || len(templates) == 0) {
		return Lease{}, &ProtocolError{Reason: "malformed admission lease: directoryRotation requires armed providers"}
	}
	return Lease{
		LeaseID:           *wire.LeaseID,
		Generation:        *wire.Generation,
		RotateBy:          *wire.RotateBy,
		Providers:         providers,
		Templates:         templates,
		DirectoryRotation: directoryRotation,
	}, nil
}

const (
	maxLeaseIdentifierBytes = 256
	maxLeaseServiceBytes    = 253
	maxLeaseCodeBytes       = 64
	maxLeaseReasonBytes     = 256
)

func validLeaseID(value string) bool {
	if strings.TrimSpace(value) == "" || len(value) > maxLeaseIdentifierBytes {
		return false
	}
	for index := 0; index < len(value); index++ {
		if value[index] <= 0x20 || value[index] >= 0x7f {
			return false
		}
	}
	return true
}

type serverAction struct {
	stopService  string
	commandID    string
	service      string
	command      string
	deadline     int64
	providers    []string
	leaseRequest *leaseRequest
}

type leaseRequest struct {
	requestID string
	service   string
	deadline  int64
}

func parseServerFrame(data []byte) (serverAction, error) {
	var probe struct {
		Type *string `json:"type"`
	}
	if err := json.Unmarshal(data, &probe); err != nil {
		return serverAction{}, &ProtocolError{Reason: fmt.Sprintf("malformed server frame: %v", err)}
	}
	if probe.Type == nil {
		return serverAction{}, &ProtocolError{Reason: "malformed server frame: missing type"}
	}
	switch *probe.Type {
	case "error":
		serverErr, err := parseErrorFrame(data)
		if err != nil {
			return serverAction{}, err
		}
		return serverAction{}, serverErr
	case "command":
		return parseCommandFrame(data)
	case "lease.request":
		return parseLeaseRequest(data)
	default:
		return serverAction{}, &ProtocolError{Reason: fmt.Sprintf("unexpected server frame type %q", *probe.Type)}
	}
}

type leaseRequestWire struct {
	Type      *string `json:"type"`
	RequestID *string `json:"requestId"`
	Service   *string `json:"service"`
	Deadline  *int64  `json:"deadline"`
}

func parseLeaseRequest(data []byte) (serverAction, error) {
	var wire leaseRequestWire
	if err := decodeStrict(data, &wire); err != nil {
		return serverAction{}, &ProtocolError{Reason: fmt.Sprintf("malformed lease request frame: %v", err)}
	}
	if wire.Type == nil || *wire.Type != "lease.request" {
		return serverAction{}, &ProtocolError{Reason: "malformed lease request frame: type must be lease.request"}
	}
	if wire.RequestID == nil || !validLeaseID(*wire.RequestID) {
		return serverAction{}, &ProtocolError{Reason: "malformed lease request frame: invalid requestId"}
	}
	if wire.Service == nil || len(*wire.Service) > maxLeaseServiceBytes {
		return serverAction{}, &ProtocolError{Reason: "malformed lease request frame: invalid service"}
	}
	if err := config.ValidateServiceName(*wire.Service); err != nil {
		return serverAction{}, &ProtocolError{Reason: fmt.Sprintf("malformed lease request frame: %v", err)}
	}
	if wire.Deadline == nil || *wire.Deadline <= 0 {
		return serverAction{}, &ProtocolError{Reason: "malformed lease request frame: deadline must be positive"}
	}
	return serverAction{leaseRequest: &leaseRequest{
		requestID: *wire.RequestID,
		service:   *wire.Service,
		deadline:  *wire.Deadline,
	}}, nil
}

type leaseResponseFrame struct {
	Type       string `json:"type"`
	RequestID  string `json:"requestId"`
	Service    string `json:"service"`
	Provider   string `json:"provider"`
	Endpoint   string `json:"endpoint"`
	Generation int64  `json:"generation"`
	ExpiresAt  int64  `json:"expiresAt"`
}

func encodeLeaseResponse(
	request leaseRequest,
	provider string,
	endpoint string,
	generation int64,
	expiresAt int64) ([]byte, error) {
	if !validLeaseID(request.requestID) || config.ValidateServiceName(request.service) != nil {
		return nil, errors.New("invalid lease response request")
	}
	if !validLeaseID(provider) || provider == "auto" {
		return nil, errors.New("invalid lease response provider")
	}
	if err := tunnel.ValidateAddress(endpoint, "endpoint"); err != nil {
		return nil, err
	}
	if generation < 1 || expiresAt <= 0 {
		return nil, errors.New("invalid lease response lease fields")
	}
	payload, err := json.Marshal(leaseResponseFrame{
		Type:       "lease.response",
		RequestID:  request.requestID,
		Service:    request.service,
		Provider:   provider,
		Endpoint:   endpoint,
		Generation: generation,
		ExpiresAt:  expiresAt,
	})
	if err != nil {
		return nil, fmt.Errorf("encode lease response: %w", err)
	}
	return payload, nil
}

type leaseErrorFrame struct {
	Type      string `json:"type"`
	RequestID string `json:"requestId"`
	Service   string `json:"service"`
	Code      string `json:"code"`
	Reason    string `json:"reason"`
}

func encodeLeaseError(request leaseRequest, code, reason string) ([]byte, error) {
	if !validLeaseID(request.requestID) || config.ValidateServiceName(request.service) != nil {
		return nil, errors.New("invalid lease error request")
	}
	if !validLeaseMessageText(code, maxLeaseCodeBytes) ||
		!validLeaseMessageText(reason, maxLeaseReasonBytes) {
		return nil, errors.New("invalid lease error fields")
	}
	payload, err := json.Marshal(leaseErrorFrame{
		Type:      "lease.error",
		RequestID: request.requestID,
		Service:   request.service,
		Code:      code,
		Reason:    reason,
	})
	if err != nil {
		return nil, fmt.Errorf("encode lease error: %w", err)
	}
	return payload, nil
}

func validLeaseMessageText(value string, max int) bool {
	if strings.TrimSpace(value) == "" || len(value) > max {
		return false
	}
	for index := 0; index < len(value); index++ {
		if value[index] < 0x20 || value[index] >= 0x7f {
			return false
		}
	}
	return true
}

type commandWire struct {
	Type      *string   `json:"type"`
	CommandID *string   `json:"commandId"`
	Command   *string   `json:"command"`
	Service   *string   `json:"service"`
	Deadline  *int64    `json:"deadline"`
	Providers *[]string `json:"providers"`
}

func parseCommandFrame(data []byte) (serverAction, error) {
	var wire commandWire
	if err := decodeStrict(data, &wire); err != nil {
		return serverAction{}, &ProtocolError{Reason: fmt.Sprintf("malformed command frame: %v", err)}
	}
	if wire.Type == nil || *wire.Type != "command" {
		return serverAction{}, &ProtocolError{Reason: "malformed command frame: type must be command"}
	}
	if wire.CommandID == nil || !validLeaseID(*wire.CommandID) {
		return serverAction{}, &ProtocolError{Reason: "malformed command frame: invalid commandId"}
	}
	if wire.Service == nil || !validLeaseID(*wire.Service) {
		return serverAction{}, &ProtocolError{Reason: "malformed command frame: invalid service"}
	}
	if wire.Deadline == nil || *wire.Deadline < 0 {
		return serverAction{}, &ProtocolError{Reason: "malformed command frame: invalid deadline"}
	}
	if wire.Command == nil {
		return serverAction{}, &ProtocolError{Reason: "malformed command frame: missing command"}
	}
	command := *wire.Command
	if err := validateCommandProviders(command, wire.Providers); err != nil {
		return serverAction{}, err
	}
	action := serverAction{
		commandID: *wire.CommandID,
		service:   *wire.Service,
		command:   command,
		deadline:  *wire.Deadline,
	}
	if wire.Providers != nil {
		action.providers = append([]string(nil), (*wire.Providers)...)
	}
	switch command {
	case "rotate-now", "supervise":
		return action, nil
	case "revoke", "teardown":
		action.stopService = *wire.Service
		return action, nil
	default:
		return serverAction{}, &ProtocolError{Reason: fmt.Sprintf("malformed command frame: unknown command %q", command)}
	}
}

func validateCommandProviders(command string, providers *[]string) error {
	var list []string
	if providers != nil {
		list = *providers
	}
	if command == "supervise" {
		if len(list) == 0 {
			return &ProtocolError{Reason: "malformed command frame: supervise requires providers"}
		}
		seen := make(map[string]bool, len(list))
		for _, provider := range list {
			if !validLeaseID(provider) || provider == "auto" {
				return &ProtocolError{Reason: "malformed command frame: invalid provider"}
			}
			if seen[provider] {
				return &ProtocolError{Reason: "malformed command frame: duplicate provider"}
			}
			seen[provider] = true
		}
		return nil
	}
	if len(list) > 0 {
		return &ProtocolError{Reason: "malformed command frame: providers are only valid for supervise"}
	}
	return nil
}

type registerFrame struct {
	Type       string          `json:"type"`
	Service    string          `json:"service"`
	Provider   string          `json:"provider"`
	Endpoint   string          `json:"endpoint"`
	ExpiresAt  int64           `json:"expiresAt"`
	Candidates []candidateWire `json:"candidates"`
}

type candidateWire struct {
	Kind      string `json:"kind"`
	Address   string `json:"address"`
	TTL       int64  `json:"ttl"`
	ExpiresAt int64  `json:"expiresAt"`
}

func encodeRegisterFrame(endpoint tunnel.Endpoint) ([]byte, error) {
	if err := config.ValidateServiceName(endpoint.Service); err != nil {
		return nil, fmt.Errorf("invalid register service: %w", err)
	}
	if !validLeaseID(endpoint.Provider) {
		return nil, errors.New("invalid register provider")
	}
	if err := tunnel.ValidateAddress(endpoint.Address, "endpoint"); err != nil {
		return nil, err
	}
	if endpoint.ExpiresAt <= 0 {
		return nil, fmt.Errorf("invalid register expiresAt: %d", endpoint.ExpiresAt)
	}
	payload, err := json.Marshal(registerFrame{
		Type:       "register",
		Service:    endpoint.Service,
		Provider:   endpoint.Provider,
		Endpoint:   endpoint.Address,
		ExpiresAt:  endpoint.ExpiresAt,
		Candidates: []candidateWire{},
	})
	if err != nil {
		return nil, fmt.Errorf("encode register frame for %s: %w", endpoint.Service, err)
	}
	return payload, nil
}

type heartbeatFrame struct {
	Type       string `json:"type"`
	Service    string `json:"service"`
	Generation int64  `json:"generation"`
	Health     string `json:"health"`
}

func encodeHeartbeat(service string, generation int64, health string) ([]byte, error) {
	if err := config.ValidateServiceName(service); err != nil {
		return nil, fmt.Errorf("invalid heartbeat service: %w", err)
	}
	if generation < 1 {
		return nil, fmt.Errorf("invalid heartbeat generation: %d", generation)
	}
	if !validHealth(health) {
		return nil, fmt.Errorf("invalid heartbeat health: %q", health)
	}
	payload, err := json.Marshal(heartbeatFrame{
		Type:       "heartbeat",
		Service:    service,
		Generation: generation,
		Health:     health,
	})
	if err != nil {
		return nil, fmt.Errorf("encode heartbeat for %s: %w", service, err)
	}
	return payload, nil
}

func validHealth(health string) bool {
	switch health {
	case "healthy", "unhealthy", "unknown":
		return true
	}
	return false
}

type commandAckFrame struct {
	Type      string `json:"type"`
	CommandID string `json:"commandId"`
	Service   string `json:"service"`
}

func encodeCommandAck(commandID, service string) ([]byte, error) {
	payload, err := json.Marshal(commandAckFrame{
		Type:      "command.ack",
		CommandID: commandID,
		Service:   service,
	})
	if err != nil {
		return nil, fmt.Errorf("encode command.ack for %s: %w", service, err)
	}
	return payload, nil
}

func parseErrorFrame(data []byte) (*ServerError, error) {
	var wire errorFrameWire
	if err := decodeStrict(data, &wire); err != nil {
		return nil, &ProtocolError{Reason: fmt.Sprintf("malformed error frame: %v", err)}
	}
	if wire.Type == nil || *wire.Type != "error" ||
		wire.Code == nil || strings.TrimSpace(*wire.Code) == "" ||
		wire.Reason == nil || strings.TrimSpace(*wire.Reason) == "" {
		return nil, &ProtocolError{Reason: "malformed error frame: type, code and reason are required"}
	}
	return &ServerError{Code: *wire.Code, Reason: *wire.Reason}, nil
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
