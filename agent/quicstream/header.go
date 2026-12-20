// Package quicstream implements the bounded PRQ1 stream protocol used on
// QUIC data-plane streams (decision 0168).
package quicstream

import (
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"strings"
)

const (
	// Magic prefixes every PRQ1 stream header.
	Magic = "PRQ1"
	// MaxNameLength bounds the directory name in a stream header.
	MaxNameLength = 255
	// MaxHeaderLength is the largest encoded header, including the name.
	MaxHeaderLength = len(Magic) + 1 + 2 + MaxNameLength

	headerPrefixLength = len(Magic) + 1 + 2
	maxLabelLength     = 63
)

// StreamType selects DATA or PROBE for one stream.
type StreamType byte

const (
	// TypeData carries opaque client bytes in both directions.
	TypeData StreamType = 0x01
	// TypeProbe checks origin reachability without sending client bytes.
	TypeProbe StreamType = 0x02
)

// Header is a validated PRQ1 stream header.
type Header struct {
	Type StreamType
	Name string
}

// EncodeHeader validates the stream type and lowercase directory name and
// returns the encoded PRQ1 header.
func EncodeHeader(kind StreamType, name string) ([]byte, error) {
	if err := validateStreamType(kind); err != nil {
		return nil, err
	}
	if err := validateDirectoryName(name); err != nil {
		return nil, err
	}
	header := make([]byte, headerPrefixLength+len(name))
	copy(header, Magic)
	header[len(Magic)] = byte(kind)
	binary.BigEndian.PutUint16(header[len(Magic)+1:], uint16(len(name)))
	copy(header[headerPrefixLength:], name)
	return header, nil
}

// ReadHeader reads and validates one PRQ1 stream header from r without
// reading past the header, so stream payload stays unread.
func ReadHeader(r io.Reader) (Header, error) {
	var prefix [headerPrefixLength]byte
	if _, err := io.ReadFull(r, prefix[:]); err != nil {
		return Header{}, fmt.Errorf("read quic stream header prefix: %w", err)
	}
	if string(prefix[:len(Magic)]) != Magic {
		return Header{}, errors.New("quic stream header has invalid magic")
	}
	kind := StreamType(prefix[len(Magic)])
	if err := validateStreamType(kind); err != nil {
		return Header{}, err
	}
	nameLength := int(binary.BigEndian.Uint16(prefix[len(Magic)+1:]))
	if nameLength < 1 || nameLength > MaxNameLength {
		return Header{}, fmt.Errorf(
			"quic stream header name length %d is outside 1..%d", nameLength, MaxNameLength)
	}
	nameBytes := make([]byte, nameLength)
	if _, err := io.ReadFull(r, nameBytes); err != nil {
		return Header{}, fmt.Errorf("read quic stream header name: %w", err)
	}
	name := string(nameBytes)
	if err := validateDirectoryName(name); err != nil {
		return Header{}, err
	}
	return Header{Type: kind, Name: name}, nil
}

func validateStreamType(kind StreamType) error {
	switch kind {
	case TypeData, TypeProbe:
		return nil
	default:
		return fmt.Errorf("quic stream header has unknown type 0x%02x", byte(kind))
	}
}

func validateDirectoryName(name string) error {
	if name == "" {
		return errors.New("directory name is empty")
	}
	if len(name) > MaxNameLength {
		return fmt.Errorf("directory name must be at most %d bytes", MaxNameLength)
	}
	for _, label := range strings.Split(name, ".") {
		if err := validateLabel(label); err != nil {
			return fmt.Errorf("directory name %q %w", name, err)
		}
	}
	return nil
}

func validateLabel(label string) error {
	if label == "" {
		return errors.New("has an empty label")
	}
	if len(label) > maxLabelLength {
		return errors.New("has a label longer than 63 bytes")
	}
	if label[0] == '-' || label[len(label)-1] == '-' {
		return errors.New("has a label starting or ending with '-'")
	}
	for index := 0; index < len(label); index++ {
		character := label[index]
		if character >= 'a' && character <= 'z' ||
			character >= '0' && character <= '9' ||
			character == '-' {
			continue
		}
		return errors.New("must contain only lowercase ASCII letters, digits, '.' or '-'")
	}
	return nil
}
