package resolve

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
)

const maxFieldBytes = 4096

// Candidate is one ranked network path returned by the directory.
type Candidate struct {
	Kind      string `json:"kind"`
	Address   string `json:"address"`
	TTL       int64  `json:"ttl"`
	ExpiresAt int64  `json:"expiresAt"`
}

// Lookup is the directory's resolution answer for one service.
type Lookup struct {
	Service    string      `json:"service"`
	Provider   string      `json:"provider"`
	Endpoint   string      `json:"endpoint"`
	Generation int64       `json:"generation"`
	IssuedAt   int64       `json:"issuedAt"`
	ExpiresAt  int64       `json:"expiresAt"`
	Health     string      `json:"health"`
	Fallback   string      `json:"fallback,omitempty"`
	Candidates []Candidate `json:"candidates"`
}

func decodeLookup(data []byte, requestedService string) (Lookup, error) {
	trimmed := bytes.TrimSpace(data)
	if len(trimmed) == 0 {
		return Lookup{}, errors.New("directory response is empty")
	}
	if trimmed[0] != '{' {
		return Lookup{}, errors.New("directory response must be a JSON object")
	}
	decoder := json.NewDecoder(bytes.NewReader(trimmed))
	decoder.DisallowUnknownFields()
	var lookup Lookup
	if err := decoder.Decode(&lookup); err != nil {
		return Lookup{}, errors.New("directory response is not valid lookup JSON")
	}
	var extra json.RawMessage
	if err := decoder.Decode(&extra); !errors.Is(err, io.EOF) {
		return Lookup{}, errors.New("directory response must contain exactly one JSON object")
	}
	if err := lookup.validate(requestedService); err != nil {
		return Lookup{}, err
	}
	return lookup, nil
}

// Validate checks a lookup against the boundary rules for the requested service.
func (l Lookup) Validate(requestedService string) error {
	return l.validate(requestedService)
}

func (l Lookup) validate(requestedService string) error {
	if l.Service != requestedService {
		return errors.New("directory response service does not match the requested service")
	}
	if l.Provider == "" {
		return errors.New("directory response is missing provider")
	}
	if err := validateText("provider", l.Provider); err != nil {
		return err
	}
	if l.Endpoint == "" {
		return errors.New("directory response is missing endpoint")
	}
	if err := validateText("endpoint", l.Endpoint); err != nil {
		return err
	}
	if l.Health != "" {
		if err := validateText("health", l.Health); err != nil {
			return err
		}
	}
	if l.Fallback != "" {
		if err := validateText("fallback", l.Fallback); err != nil {
			return err
		}
	}
	if l.Generation < 0 {
		return errors.New("directory response has a negative generation")
	}
	if l.IssuedAt < 0 {
		return errors.New("directory response has a negative issuedAt")
	}
	if l.ExpiresAt <= 0 {
		return errors.New("directory response is missing expiresAt")
	}
	if l.Candidates == nil {
		return errors.New("directory response is missing candidates")
	}
	for index, candidate := range l.Candidates {
		if err := candidate.validate(index); err != nil {
			return err
		}
	}
	return nil
}

func (c Candidate) validate(index int) error {
	if c.Kind == "" {
		return fmt.Errorf("directory response candidates[%d] is missing kind", index)
	}
	if err := validateText(fmt.Sprintf("candidates[%d].kind", index), c.Kind); err != nil {
		return err
	}
	if c.Address == "" {
		return fmt.Errorf("directory response candidates[%d] is missing address", index)
	}
	if err := validateText(fmt.Sprintf("candidates[%d].address", index), c.Address); err != nil {
		return err
	}
	if c.TTL < 0 || c.ExpiresAt < 0 {
		return fmt.Errorf("directory response candidates[%d] has negative timing fields", index)
	}
	return nil
}

func validateText(field, value string) error {
	if len(value) > maxFieldBytes {
		return fmt.Errorf("directory response %s is too long", field)
	}
	for index := 0; index < len(value); index++ {
		character := value[index]
		if character < 0x20 || character == 0x7f {
			return fmt.Errorf("directory response %s contains control characters", field)
		}
	}
	return nil
}
