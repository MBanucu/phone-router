package config

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
)

func decodeConfig(data []byte) (Config, error) {
	trimmed := bytes.TrimSpace(data)
	if len(trimmed) == 0 {
		return Config{}, errors.New("config is empty")
	}
	if trimmed[0] != '{' {
		return Config{}, errors.New("config must be a JSON object")
	}
	if err := rejectDuplicateKeys(trimmed); err != nil {
		return Config{}, err
	}
	decoder := json.NewDecoder(bytes.NewReader(trimmed))
	decoder.DisallowUnknownFields()
	var cfg Config
	if err := decoder.Decode(&cfg); err != nil {
		return Config{}, err
	}
	if err := requireEOF(decoder); err != nil {
		return Config{}, err
	}
	return cfg, nil
}

func requireEOF(decoder *json.Decoder) error {
	var extra json.RawMessage
	err := decoder.Decode(&extra)
	if errors.Is(err, io.EOF) {
		return nil
	}
	if err == nil {
		return errors.New("config must contain exactly one JSON value")
	}
	return err
}

type jsonFrame struct {
	object    bool
	expectKey bool
	keys      map[string]bool
}

func rejectDuplicateKeys(data []byte) error {
	decoder := json.NewDecoder(bytes.NewReader(data))
	var stack []jsonFrame
	for {
		token, err := decoder.Token()
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err != nil {
			return err
		}
		if delimiter, ok := token.(json.Delim); ok {
			stack, err = applyDelimiter(stack, delimiter)
			if err != nil {
				return err
			}
			continue
		}
		if len(stack) == 0 {
			continue
		}
		top := &stack[len(stack)-1]
		if top.object && top.expectKey {
			key, ok := token.(string)
			if !ok {
				return errors.New("object key must be a string")
			}
			if top.keys[key] {
				return fmt.Errorf("duplicate config key %q", key)
			}
			top.keys[key] = true
			top.expectKey = false
			continue
		}
		if top.object {
			top.expectKey = true
		}
	}
}

func applyDelimiter(stack []jsonFrame, delimiter json.Delim) ([]jsonFrame, error) {
	switch delimiter {
	case '{':
		return append(stack, jsonFrame{object: true, expectKey: true, keys: map[string]bool{}}), nil
	case '[':
		return append(stack, jsonFrame{object: false}), nil
	case '}', ']':
		if len(stack) == 0 {
			return stack, fmt.Errorf("unexpected %q", delimiter)
		}
		stack = stack[:len(stack)-1]
		if len(stack) > 0 && stack[len(stack)-1].object {
			stack[len(stack)-1].expectKey = true
		}
		return stack, nil
	default:
		return stack, fmt.Errorf("unexpected delimiter %q", delimiter)
	}
}
