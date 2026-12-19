package dnswire

import (
	"encoding/binary"
	"errors"
	"fmt"
	"net"
)

const (
	flagQR       uint16 = 0x8000
	flagAA       uint16 = 0x0400
	flagRD       uint16 = 0x0100
	flagRA       uint16 = 0x0080
	opcodeMask   uint16 = 0x7800
	rcodeMask    uint16 = 0x000f
	maxRCodeWire uint16 = 0x000f
)

// ParseQuery validates and decodes one standard DNS query packet.
func ParseQuery(packet []byte) (Query, error) {
	if len(packet) < HeaderSize {
		return Query{}, errors.New("DNS packet is shorter than a header")
	}
	flags := binary.BigEndian.Uint16(packet[2:4])
	if flags&flagQR != 0 {
		return Query{}, errors.New("DNS packet is a response, not a query")
	}
	if binary.BigEndian.Uint16(packet[4:6]) != 1 {
		return Query{}, errors.New("DNS query must contain exactly one question")
	}
	labels, next, err := parseName(packet, HeaderSize)
	if err != nil {
		return Query{}, err
	}
	if next+4 > len(packet) {
		return Query{}, errors.New("DNS question is truncated")
	}
	return Query{
		ID:     binary.BigEndian.Uint16(packet[0:2]),
		Flags:  flags,
		Labels: labels,
		Name:   nameFromLabels(labels),
		Type:   Type(binary.BigEndian.Uint16(packet[next : next+2])),
		Class:  Class(binary.BigEndian.Uint16(packet[next+2 : next+4])),
	}, nil
}

// BuildResponse encodes a response for a previously parsed query.
func BuildResponse(query Query, response Response) ([]byte, error) {
	if uint16(response.RCode) > maxRCodeWire {
		return nil, fmt.Errorf("DNS rcode is out of range: %d", response.RCode)
	}
	if len(response.Answers) > 0xffff {
		return nil, errors.New("DNS answer count exceeds 65535")
	}
	questionName, err := encodeName(query.Labels)
	if err != nil {
		return nil, err
	}
	packet := make([]byte, HeaderSize, HeaderSize+len(questionName)+4+len(response.Answers)*16)
	binary.BigEndian.PutUint16(packet[0:2], query.ID)
	binary.BigEndian.PutUint16(packet[2:4], responseFlags(query.Flags, response))
	binary.BigEndian.PutUint16(packet[4:6], 1)
	binary.BigEndian.PutUint16(packet[6:8], uint16(len(response.Answers)))
	packet = append(packet, questionName...)
	packet = binary.BigEndian.AppendUint16(packet, uint16(query.Type))
	packet = binary.BigEndian.AppendUint16(packet, uint16(query.Class))
	for _, answer := range response.Answers {
		data, err := answerData(answer)
		if err != nil {
			return nil, err
		}
		packet = appendAnswer(packet, answer.Type, answer.TTL, data)
	}
	if len(packet) > MaxPacketSize {
		return nil, fmt.Errorf("DNS response is %d bytes, limit is %d", len(packet), MaxPacketSize)
	}
	return packet, nil
}

// BuildErrorResponse encodes a header-only error reply for a malformed or
// unsupported packet, returning nil when no reply may safely be sent.
func BuildErrorResponse(rawPacket []byte, response Response) []byte {
	if len(rawPacket) < 2 || uint16(response.RCode) > maxRCodeWire {
		return nil
	}
	var queryFlags uint16
	if len(rawPacket) >= 4 {
		queryFlags = binary.BigEndian.Uint16(rawPacket[2:4])
		if queryFlags&flagQR != 0 {
			return nil
		}
	}
	packet := make([]byte, HeaderSize)
	copy(packet[0:2], rawPacket[0:2])
	binary.BigEndian.PutUint16(packet[2:4], responseFlags(queryFlags, response))
	return packet
}

// ValidateResponse fails closed unless response is a bounded, structurally
// valid reply to the given query packet.
func ValidateResponse(query, response []byte) error {
	if len(query) < HeaderSize {
		return errors.New("DNS query is shorter than a header")
	}
	if len(response) < HeaderSize {
		return errors.New("DNS response is shorter than a header")
	}
	if len(response) >= MaxPacketSize {
		return errors.New("DNS response exceeds the resolver buffer")
	}
	if binary.BigEndian.Uint16(response[0:2]) != binary.BigEndian.Uint16(query[0:2]) {
		return errors.New("DNS response transaction id does not match")
	}
	if response[2]&0x80 == 0 {
		return errors.New("DNS packet is not a response")
	}
	return validateResponseStructure(response)
}

func validateResponseStructure(packet []byte) error {
	counts := [4]int{
		int(binary.BigEndian.Uint16(packet[4:6])),
		int(binary.BigEndian.Uint16(packet[6:8])),
		int(binary.BigEndian.Uint16(packet[8:10])),
		int(binary.BigEndian.Uint16(packet[10:12])),
	}
	offset := HeaderSize
	for index := 0; index < counts[0]; index++ {
		_, next, err := parseName(packet, offset)
		if err != nil {
			return fmt.Errorf("DNS question %d: %w", index, err)
		}
		if next+4 > len(packet) {
			return errors.New("DNS question is truncated")
		}
		offset = next + 4
	}
	recordCount := counts[1] + counts[2] + counts[3]
	for index := 0; index < recordCount; index++ {
		_, next, err := parseName(packet, offset)
		if err != nil {
			return fmt.Errorf("DNS record %d: %w", index, err)
		}
		if next+10 > len(packet) {
			return errors.New("DNS record is truncated")
		}
		dataLength := int(binary.BigEndian.Uint16(packet[next+8 : next+10]))
		dataStart := next + 10
		if dataStart+dataLength > len(packet) {
			return errors.New("DNS record data is truncated")
		}
		offset = dataStart + dataLength
	}
	if offset != len(packet) {
		return errors.New("DNS response has trailing bytes")
	}
	return nil
}

func responseFlags(queryFlags uint16, response Response) uint16 {
	flags := flagQR
	flags |= queryFlags & opcodeMask
	flags |= queryFlags & flagRD
	if response.Authoritative {
		flags |= flagAA
	}
	if response.RecursionAvailable {
		flags |= flagRA
	}
	return flags | (uint16(response.RCode) & rcodeMask)
}

func answerData(answer Answer) ([]byte, error) {
	switch answer.Type {
	case TypeA:
		if len(answer.Data) != net.IPv4len {
			return nil, fmt.Errorf("DNS A answer length is %d, want %d", len(answer.Data), net.IPv4len)
		}
	case TypeAAAA:
		if len(answer.Data) != net.IPv6len {
			return nil, fmt.Errorf("DNS AAAA answer length is %d, want %d", len(answer.Data), net.IPv6len)
		}
	default:
		return nil, fmt.Errorf("unsupported DNS answer type: %d", answer.Type)
	}
	return answer.Data, nil
}

func appendAnswer(packet []byte, recordType Type, ttl uint32, data []byte) []byte {
	packet = append(packet, 0xC0, 0x0C)
	packet = binary.BigEndian.AppendUint16(packet, uint16(recordType))
	packet = binary.BigEndian.AppendUint16(packet, uint16(ClassIN))
	packet = binary.BigEndian.AppendUint32(packet, ttl)
	packet = binary.BigEndian.AppendUint16(packet, uint16(len(data)))
	return append(packet, data...)
}
