package client

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"

	"github.com/MBanucu/phone-router/agent/config"
)

// Lease is the admission lease granted for one service manifest.
type Lease struct {
	LeaseID    string `json:"leaseId"`
	Generation int64  `json:"generation"`
	RotateBy   int64  `json:"rotateBy"`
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
	LeaseID    *string `json:"leaseId"`
	Generation *int64  `json:"generation"`
	RotateBy   *int64  `json:"rotateBy"`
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
	payload, err := json.Marshal(manifest{
		Type:        "manifest",
		Service:     service.Name,
		TunnelOwner: "supervised",
		Prefer:      []string{service.Provider},
		Constraints: map[string]any{},
		Upstream:    fmt.Sprintf("http://127.0.0.1:%d", service.LocalPort),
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
	return Lease{
		LeaseID:    *wire.LeaseID,
		Generation: *wire.Generation,
		RotateBy:   *wire.RotateBy,
	}, nil
}

func validLeaseID(value string) bool {
	if strings.TrimSpace(value) == "" || len(value) > 256 {
		return false
	}
	for index := 0; index < len(value); index++ {
		if value[index] <= 0x20 || value[index] >= 0x7f {
			return false
		}
	}
	return true
}

func parseServerFrame(data []byte) error {
	var probe struct {
		Type *string `json:"type"`
	}
	if err := json.Unmarshal(data, &probe); err != nil {
		return &ProtocolError{Reason: fmt.Sprintf("malformed server frame: %v", err)}
	}
	if probe.Type == nil {
		return &ProtocolError{Reason: "malformed server frame: missing type"}
	}
	if *probe.Type == "error" {
		serverErr, err := parseErrorFrame(data)
		if err != nil {
			return err
		}
		return serverErr
	}
	return &ProtocolError{Reason: fmt.Sprintf("unexpected server frame type %q", *probe.Type)}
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
