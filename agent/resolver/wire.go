package resolver

import (
	"encoding/binary"
	"errors"
	"strings"
)

const (
	dnsHeaderSize = 12
	dnsMaxNameLen = 255
	dnsMaxJumps   = 20

	dnsTypeA    uint16 = 1
	dnsTypeAAAA uint16 = 28
	dnsClassIN  uint16 = 1

	rcodeNoError  uint16 = 0
	rcodeFormErr  uint16 = 1
	rcodeServFail uint16 = 2
	rcodeNXDomain uint16 = 3
	rcodeNotImp   uint16 = 4
	rcodeRefused  uint16 = 5
)

type dnsQuery struct {
	ID          uint16
	Flags       uint16
	Labels      []string
	Name        string
	Type        uint16
	Class       uint16
	QuestionEnd int
}

type dnsAnswer struct {
	Type uint16
	TTL  uint32
	Data []byte
}

func parseDNSQuery(packet []byte) (dnsQuery, error) {
	if len(packet) < dnsHeaderSize {
		return dnsQuery{}, errors.New("DNS packet is shorter than a header")
	}
	flags := binary.BigEndian.Uint16(packet[2:4])
	if flags&0x8000 != 0 {
		return dnsQuery{}, errors.New("DNS packet is a response, not a query")
	}
	if binary.BigEndian.Uint16(packet[4:6]) != 1 {
		return dnsQuery{}, errors.New("DNS query must contain exactly one question")
	}
	labels, next, err := parseDNSName(packet, dnsHeaderSize)
	if err != nil {
		return dnsQuery{}, err
	}
	if next+4 > len(packet) {
		return dnsQuery{}, errors.New("DNS question is truncated")
	}
	return dnsQuery{
		ID:          binary.BigEndian.Uint16(packet[0:2]),
		Flags:       flags,
		Labels:      labels,
		Name:        strings.Join(labels, "."),
		Type:        binary.BigEndian.Uint16(packet[next : next+2]),
		Class:       binary.BigEndian.Uint16(packet[next+2 : next+4]),
		QuestionEnd: next + 4,
	}, nil
}

func parseDNSName(packet []byte, start int) ([]string, int, error) {
	var labels []string
	position := start
	next := -1
	totalLength := 0
	for jumps := 0; ; {
		if position >= len(packet) {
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
			position = int(length&0x3F)<<8 | int(packet[position+1])
			jumps++
			if jumps > dnsMaxJumps {
				return nil, 0, errors.New("DNS name pointer loop")
			}
			continue
		}
		if length&0xC0 != 0 {
			return nil, 0, errors.New("DNS name has an unsupported label type")
		}
		if position+1+length > len(packet) {
			return nil, 0, errors.New("DNS label is truncated")
		}
		totalLength += length + 1
		if totalLength > dnsMaxNameLen {
			return nil, 0, errors.New("DNS name is longer than 255 bytes")
		}
		labels = append(labels, string(packet[position+1:position+1+length]))
		position += 1 + length
	}
}

func buildDNSResponse(
	query dnsQuery,
	rawQuery []byte,
	answers []dnsAnswer,
	rcode uint16,
	authoritative bool) []byte {
	question := rawQuery[dnsHeaderSize:query.QuestionEnd]
	response := make([]byte, dnsHeaderSize, dnsHeaderSize+len(question)+len(answers)*16)
	binary.BigEndian.PutUint16(response[0:2], query.ID)
	binary.BigEndian.PutUint16(response[2:4], responseFlags(query.Flags, rcode, authoritative))
	binary.BigEndian.PutUint16(response[4:6], 1)
	binary.BigEndian.PutUint16(response[6:8], uint16(len(answers)))
	response = append(response, question...)
	for _, answer := range answers {
		response = appendDNSAnswer(response, answer)
	}
	return response
}

func responseFlags(queryFlags, rcode uint16, authoritative bool) uint16 {
	flags := uint16(0x8000 | 0x0080)
	flags |= queryFlags & 0x0100
	flags |= queryFlags & 0x7800
	if authoritative {
		flags |= 0x0400
	}
	return flags | (rcode & 0x000F)
}

func appendDNSAnswer(response []byte, answer dnsAnswer) []byte {
	response = append(response, 0xC0, 0x0C)
	response = binary.BigEndian.AppendUint16(response, answer.Type)
	response = binary.BigEndian.AppendUint16(response, dnsClassIN)
	response = binary.BigEndian.AppendUint32(response, answer.TTL)
	response = binary.BigEndian.AppendUint16(response, uint16(len(answer.Data)))
	return append(response, answer.Data...)
}

func buildDNSError(rawPacket []byte, rcode uint16) []byte {
	if len(rawPacket) < dnsHeaderSize {
		return nil
	}
	originalFlags := binary.BigEndian.Uint16(rawPacket[2:4])
	if originalFlags&0x8000 != 0 {
		return nil
	}
	response := make([]byte, dnsHeaderSize)
	copy(response[0:2], rawPacket[0:2])
	binary.BigEndian.PutUint16(response[2:4], responseFlags(originalFlags, rcode, false))
	return response
}
