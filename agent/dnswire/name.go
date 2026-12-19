package dnswire

import (
	"errors"
	"fmt"
	"strings"
)

func parseName(packet []byte, start int) ([]string, int, error) {
	var labels []string
	position := start
	next := -1
	wireBytes := 0
	jumps := 0
	seenTargets := make(map[int]bool)
	for {
		if position < 0 || position >= len(packet) {
			return nil, 0, errors.New("DNS name is truncated")
		}
		length := int(packet[position])
		if length == 0 {
			if next < 0 {
				next = position + 1
			}
			return labels, next, nil
		}
		if length&0xC0 == 0xC0 {
			if position+1 >= len(packet) {
				return nil, 0, errors.New("DNS name pointer is truncated")
			}
			if next < 0 {
				next = position + 2
			}
			target := int(length&0x3F)<<8 | int(packet[position+1])
			if target < HeaderSize || target >= len(packet) {
				return nil, 0, errors.New("DNS name pointer is out of bounds")
			}
			if target >= position {
				return nil, 0, errors.New("DNS name pointer must point backwards")
			}
			if seenTargets[target] {
				return nil, 0, errors.New("DNS name pointer loop")
			}
			seenTargets[target] = true
			jumps++
			if jumps > maxPointerJumps {
				return nil, 0, errors.New("DNS name pointer loop")
			}
			position = target
			continue
		}
		if length&0xC0 != 0 {
			return nil, 0, errors.New("DNS name has an unsupported label type")
		}
		if position+1+length > len(packet) {
			return nil, 0, errors.New("DNS label is truncated")
		}
		wireBytes += length + 1
		if wireBytes+1 > MaxNameBytes {
			return nil, 0, errors.New("DNS name is longer than 255 bytes")
		}
		label := packet[position+1 : position+1+length]
		if err := validateLabel(label); err != nil {
			return nil, 0, err
		}
		labels = append(labels, string(label))
		position += 1 + length
	}
}

func encodeName(labels []string) ([]byte, error) {
	out := make([]byte, 0, len(labels)*8+1)
	for _, label := range labels {
		if len(label) > MaxLabelBytes {
			return nil, fmt.Errorf("DNS label is longer than %d bytes", MaxLabelBytes)
		}
		if err := validateLabel([]byte(label)); err != nil {
			return nil, err
		}
		if len(out)+len(label)+2 > MaxNameBytes {
			return nil, errors.New("DNS name is longer than 255 bytes")
		}
		out = append(out, byte(len(label)))
		out = append(out, label...)
	}
	return append(out, 0), nil
}

func validateLabel(label []byte) error {
	if len(label) == 0 {
		return errors.New("DNS label must not be empty")
	}
	if len(label) > MaxLabelBytes {
		return fmt.Errorf("DNS label is longer than %d bytes", MaxLabelBytes)
	}
	for _, character := range label {
		if character < 0x20 || character == 0x7f || character == '.' {
			return fmt.Errorf("DNS label contains an invalid character: %q", character)
		}
	}
	return nil
}

func nameFromLabels(labels []string) string {
	return strings.Join(labels, ".")
}
