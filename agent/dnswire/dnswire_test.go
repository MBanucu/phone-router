package dnswire

import (
	"bytes"
	"encoding/binary"
	"io"
	"net"
	"strings"
	"testing"
)

func wireName(labels ...string) []byte {
	var out []byte
	for _, label := range labels {
		out = append(out, byte(len(label)))
		out = append(out, label...)
	}
	return append(out, 0)
}

func queryPacket(
	id, flags, qdcount uint16,
	questionName []byte,
	qtype Type,
	class Class) []byte {
	out := make([]byte, HeaderSize)
	binary.BigEndian.PutUint16(out[0:2], id)
	binary.BigEndian.PutUint16(out[2:4], flags)
	binary.BigEndian.PutUint16(out[4:6], qdcount)
	out = append(out, questionName...)
	out = binary.BigEndian.AppendUint16(out, uint16(qtype))
	out = binary.BigEndian.AppendUint16(out, uint16(class))
	return out
}

func standardQuery(id uint16, labels ...string) []byte {
	return queryPacket(id, 0x0100, 1, wireName(labels...), TypeA, ClassIN)
}

func TestParseQueryDecodesStandardQuestion(t *testing.T) {
	packet := standardQuery(0x1234, "HeRdR", "DIR")
	query, err := ParseQuery(packet)
	if err != nil {
		t.Fatalf("ParseQuery returned error: %v", err)
	}
	if query.ID != 0x1234 || query.Flags != 0x0100 || query.Opcode() != 0 {
		t.Fatalf("query header = id %#x flags %#x opcode %d; want id 0x1234 flags 0x0100 opcode 0",
			query.ID, query.Flags, query.Opcode())
	}
	if len(query.Labels) != 2 || query.Labels[0] != "HeRdR" || query.Labels[1] != "DIR" {
		t.Fatalf("query labels = %v, want [HeRdR DIR]", query.Labels)
	}
	if query.Name != "HeRdR.DIR" {
		t.Fatalf("query name = %q, want HeRdR.DIR", query.Name)
	}
	if query.Type != TypeA || query.Class != ClassIN {
		t.Fatalf("query type/class = %d/%d, want A/IN", query.Type, query.Class)
	}
}

func TestParseQueryDecodesOpcode(t *testing.T) {
	packet := queryPacket(1, 0x0900, 1, wireName("example", "com"), TypeAAAA, 3)
	query, err := ParseQuery(packet)
	if err != nil {
		t.Fatalf("ParseQuery returned error: %v", err)
	}
	if query.Opcode() != 1 {
		t.Fatalf("opcode = %d, want 1", query.Opcode())
	}
	if query.Type != TypeAAAA || query.Class != 3 {
		t.Fatalf("type/class = %d/%d, want AAAA/3", query.Type, query.Class)
	}
}

func TestParseQueryRejectsMalformedPackets(t *testing.T) {
	oversizedName := wireName(
		strings.Repeat("a", 63),
		strings.Repeat("b", 63),
		strings.Repeat("c", 63),
		strings.Repeat("d", 62),
	)
	if len(oversizedName) != 256 {
		t.Fatalf("oversized name wire length = %d, want 256", len(oversizedName))
	}
	forwardPointer := []byte{0xC0, 0x12}
	forwardPointer = append(forwardPointer, make([]byte, 8)...)
	loopPointer := []byte{0xC0, 0x0C}
	loopPointer = append(loopPointer, make([]byte, 10)...)
	headerPointer := []byte{0xC0, 0x00}
	headerPointer = append(headerPointer, make([]byte, 10)...)

	cases := []struct {
		name   string
		packet []byte
	}{
		{"too short", []byte{0x12, 0x34, 0x01}},
		{"response packet", queryPacket(1, 0x8100, 1, wireName("a"), TypeA, ClassIN)},
		{"zero questions", queryPacket(1, 0x0100, 0, wireName("a"), TypeA, ClassIN)},
		{"two questions", queryPacket(1, 0x0100, 2, wireName("a"), TypeA, ClassIN)},
		{"truncated question", standardQuery(1, "a")[:len(standardQuery(1, "a"))-1]},
		{"unsupported label type", queryPacket(1, 0x0100, 1, []byte{0x40, 0, 0, 1, 0, 1}, TypeA, ClassIN)},
		{"truncated label", queryPacket(1, 0x0100, 1, []byte{5, 'a', 'b', 0}, TypeA, ClassIN)},
		{"truncated name terminator", queryPacket(1, 0x0100, 1, []byte{1, 'a'}, TypeA, ClassIN)},
		{"oversized name", queryPacket(1, 0x0100, 1, oversizedName, TypeA, ClassIN)},
		{"forward pointer", queryPacket(1, 0x0100, 1, forwardPointer, TypeA, ClassIN)},
		{"pointer loop", queryPacket(1, 0x0100, 1, loopPointer, TypeA, ClassIN)},
		{"pointer into header", queryPacket(1, 0x0100, 1, headerPointer, TypeA, ClassIN)},
		{"control character in label", queryPacket(1, 0x0100, 1, wireName("bad\x01name"), TypeA, ClassIN)},
		{"NUL in label", queryPacket(1, 0x0100, 1, []byte{3, 'a', 0, 'b', 0, 0, 1, 0, 1}, TypeA, ClassIN)},
		{"dot inside label", queryPacket(1, 0x0100, 1, wireName("bad.name"), TypeA, ClassIN)},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if _, err := ParseQuery(tc.packet); err == nil {
				t.Fatalf("ParseQuery accepted malformed packet %x", tc.packet)
			}
		})
	}
}

func TestParseQueryAllowsRootName(t *testing.T) {
	query, err := ParseQuery(queryPacket(7, 0x0100, 1, []byte{0}, TypeA, ClassIN))
	if err != nil {
		t.Fatalf("ParseQuery root returned error: %v", err)
	}
	if len(query.Labels) != 0 || query.Name != "" {
		t.Fatalf("root query labels/name = %v/%q, want empty", query.Labels, query.Name)
	}
}

func TestBuildResponseEncodesQuestionAnswersAndFlags(t *testing.T) {
	query, err := ParseQuery(queryPacket(0x4321, 0x0100, 1, wireName("HeRdR", "Dir"), TypeA, ClassIN))
	if err != nil {
		t.Fatalf("ParseQuery returned error: %v", err)
	}
	response, err := BuildResponse(query, Response{
		RCode:              RCodeNoError,
		Authoritative:      true,
		RecursionAvailable: true,
		Answers: []Answer{
			{Type: TypeA, TTL: 30, Data: net.IPv4(127, 0, 0, 9).To4()},
			{Type: TypeAAAA, TTL: 20, Data: net.ParseIP("::1").To16()},
		},
	})
	if err != nil {
		t.Fatalf("BuildResponse returned error: %v", err)
	}
	if got := binary.BigEndian.Uint16(response[0:2]); got != 0x4321 {
		t.Fatalf("response id = %#x, want 0x4321", got)
	}
	wantFlags := uint16(0x8000 | 0x0080 | 0x0100 | 0x0400 | uint16(RCodeNoError))
	if got := binary.BigEndian.Uint16(response[2:4]); got != wantFlags {
		t.Fatalf("response flags = %#x, want %#x", got, wantFlags)
	}
	if binary.BigEndian.Uint16(response[4:6]) != 1 ||
		binary.BigEndian.Uint16(response[6:8]) != 2 ||
		binary.BigEndian.Uint16(response[8:10]) != 0 ||
		binary.BigEndian.Uint16(response[10:12]) != 0 {
		t.Fatalf("response counts = %x, want qd=1 an=2 ns=0 ar=0", response[4:12])
	}
	offset := HeaderSize
	wantName := wireName("HeRdR", "Dir")
	if !bytes.Equal(response[offset:offset+len(wantName)], wantName) {
		t.Fatalf("response question name = %x, want %x", response[offset:offset+len(wantName)], wantName)
	}
	offset += len(wantName)
	if binary.BigEndian.Uint16(response[offset:offset+2]) != uint16(TypeA) ||
		binary.BigEndian.Uint16(response[offset+2:offset+4]) != uint16(ClassIN) {
		t.Fatalf("response question type/class = %x, want A/IN", response[offset:offset+4])
	}
	offset += 4
	wantA := []byte{
		0xC0, 0x0C,
		0x00, byte(TypeA), 0x00, byte(ClassIN),
		0, 0, 0, 30,
		0, 4, 127, 0, 0, 9,
	}
	if !bytes.Equal(response[offset:offset+len(wantA)], wantA) {
		t.Fatalf("first answer = %x, want %x", response[offset:offset+len(wantA)], wantA)
	}
	offset += len(wantA)
	if got := binary.BigEndian.Uint16(response[offset:offset+2]); got != uint16(TypeAAAA) {
		t.Fatalf("second answer type = %d, want AAAA", got)
	}
	if got := binary.BigEndian.Uint16(response[offset+8 : offset+10]); got != 16 {
		t.Fatalf("second answer rdlength = %d, want 16", got)
	}
	if err := ValidateResponse(queryPacketBytes(query, 0x0100), response); err != nil {
		t.Fatalf("ValidateResponse rejected built response: %v", err)
	}
}

func queryPacketBytes(query Query, flags uint16) []byte {
	return queryPacket(query.ID, flags, 1, wireName(query.Labels...), query.Type, query.Class)
}

func TestBuildResponseEchoesOpcodeAndRCode(t *testing.T) {
	query, err := ParseQuery(queryPacket(2, 0x0900, 1, wireName("example", "com"), TypeA, ClassIN))
	if err != nil {
		t.Fatalf("ParseQuery returned error: %v", err)
	}
	response, err := BuildResponse(query, Response{
		RCode:              RCodeNotImp,
		RecursionAvailable: true,
	})
	if err != nil {
		t.Fatalf("BuildResponse returned error: %v", err)
	}
	wantFlags := uint16(0x8000 | 0x0080 | 0x0800 | 0x0100 | uint16(RCodeNotImp))
	if got := binary.BigEndian.Uint16(response[2:4]); got != wantFlags {
		t.Fatalf("response flags = %#x, want %#x", got, wantFlags)
	}
}

func TestBuildResponseRejectsInvalidInput(t *testing.T) {
	query, err := ParseQuery(standardQuery(1, "a"))
	if err != nil {
		t.Fatalf("ParseQuery returned error: %v", err)
	}
	cases := []struct {
		name     string
		query    Query
		response Response
	}{
		{"rcode out of range", query, Response{RCode: RCode(16)}},
		{"A wrong length", query, Response{Answers: []Answer{{Type: TypeA, TTL: 1, Data: []byte{1, 2, 3}}}}},
		{"AAAA wrong length", query, Response{Answers: []Answer{{Type: TypeAAAA, TTL: 1, Data: make([]byte, 4)}}}},
		{"unsupported answer type", query, Response{Answers: []Answer{{Type: 16, TTL: 1, Data: []byte("txt")}}}},
		{"label too long", Query{ID: 1, Labels: []string{strings.Repeat("a", 64)}}, Response{}},
		{"label with control character", Query{ID: 1, Labels: []string{"bad\x01"}}, Response{}},
		{"label with dot", Query{ID: 1, Labels: []string{"bad.name"}}, Response{}},
		{"name too long", Query{ID: 1, Labels: []string{
			strings.Repeat("a", 63),
			strings.Repeat("b", 63),
			strings.Repeat("c", 63),
			strings.Repeat("d", 62),
		}}, Response{}},
		{"empty question labels with invalid type", query, Response{Answers: []Answer{{Type: TypeA, TTL: 1, Data: make([]byte, 4)}}}},
	}
	cases[len(cases)-1].response.RCode = RCode(16)
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if _, err := BuildResponse(tc.query, tc.response); err == nil {
				t.Fatal("BuildResponse accepted invalid input")
			}
		})
	}
}

func TestBuildErrorResponseHandlesMalformedAndResponsePackets(t *testing.T) {
	if got := BuildErrorResponse(nil, Response{RCode: RCodeFormErr}); got != nil {
		t.Fatalf("nil packet response = %x, want nil", got)
	}
	if got := BuildErrorResponse([]byte{0x12}, Response{RCode: RCodeFormErr}); got != nil {
		t.Fatalf("one-byte packet response = %x, want nil", got)
	}
	short := BuildErrorResponse([]byte{0x12, 0x34}, Response{RCode: RCodeFormErr})
	if len(short) != HeaderSize || binary.BigEndian.Uint16(short[0:2]) != 0x1234 {
		t.Fatalf("short packet response = %x, want header for id 0x1234", short)
	}
	if got := binary.BigEndian.Uint16(short[2:4]); got != uint16(0x8000|uint16(RCodeFormErr)) {
		t.Fatalf("short packet response flags = %#x, want QR FORMERR", got)
	}

	malformed := queryPacket(0x2222, 0x0100, 1, []byte{5, 'a'}, TypeA, ClassIN)
	formErr := BuildErrorResponse(malformed, Response{RCode: RCodeFormErr, RecursionAvailable: true})
	if len(formErr) != HeaderSize || binary.BigEndian.Uint16(formErr[0:2]) != 0x2222 {
		t.Fatalf("malformed packet response = %x, want header for id 0x2222", formErr)
	}
	wantFlags := uint16(0x8000 | 0x0080 | 0x0100 | uint16(RCodeFormErr))
	if got := binary.BigEndian.Uint16(formErr[2:4]); got != wantFlags {
		t.Fatalf("malformed packet response flags = %#x, want %#x", got, wantFlags)
	}
	if binary.BigEndian.Uint16(formErr[4:6]) != 0 {
		t.Fatalf("error response qdcount = %d, want 0", binary.BigEndian.Uint16(formErr[4:6]))
	}

	responsePacket := queryPacket(0x3333, 0x8100, 1, wireName("a"), TypeA, ClassIN)
	if got := BuildErrorResponse(responsePacket, Response{RCode: RCodeFormErr}); got != nil {
		t.Fatalf("response packet error reply = %x, want nil", got)
	}
}

func TestValidateResponseChecksHeaderAndStructure(t *testing.T) {
	queryPacket := standardQuery(0x4444, "herdr", "dir")
	query, err := ParseQuery(queryPacket)
	if err != nil {
		t.Fatalf("ParseQuery returned error: %v", err)
	}
	response, err := BuildResponse(query, Response{
		RCode:              RCodeNoError,
		Authoritative:      true,
		RecursionAvailable: true,
		Answers:            []Answer{{Type: TypeA, TTL: 30, Data: net.IPv4(127, 0, 0, 1).To4()}},
	})
	if err != nil {
		t.Fatalf("BuildResponse returned error: %v", err)
	}
	if err := ValidateResponse(queryPacket, response); err != nil {
		t.Fatalf("ValidateResponse rejected valid response: %v", err)
	}

	cases := []struct {
		name     string
		query    []byte
		response []byte
	}{
		{"too short", queryPacket, response[:HeaderSize-1]},
		{"buffer full", queryPacket, make([]byte, MaxPacketSize)},
		{"id mismatch", queryPacket, func() []byte {
			clone := append([]byte(nil), response...)
			binary.BigEndian.PutUint16(clone[0:2], 0x9999)
			return clone
		}()},
		{"not a response", queryPacket, func() []byte {
			clone := append([]byte(nil), response...)
			clone[2] &^= 0x80
			return clone
		}()},
		{"truncated answer", queryPacket, func() []byte {
			clone := append([]byte(nil), response...)
			return clone[:len(clone)-1]
		}()},
		{"truncated question", queryPacket, func() []byte {
			clone := append([]byte(nil), response[:HeaderSize+2]...)
			return clone
		}()},
		{"pointer loop in answer", queryPacket, func() []byte {
			clone := append([]byte(nil), response...)
			offset := HeaderSize + len(wireName("herdr", "dir")) + 4
			binary.BigEndian.PutUint16(clone[offset:offset+2], 0xC000|uint16(offset))
			return clone
		}()},
		{"answer count exceeds packet", queryPacket, func() []byte {
			clone := append([]byte(nil), response...)
			binary.BigEndian.PutUint16(clone[6:8], 2)
			return clone
		}()},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			if err := ValidateResponse(tc.query, tc.response); err == nil {
				t.Fatal("ValidateResponse accepted malformed response")
			}
		})
	}
}

func TestTCPMessageFramingRoundTripAndBounds(t *testing.T) {
	message := standardQuery(0x5555, "herdr", "dir")
	var framed bytes.Buffer
	if err := WriteTCPMessage(&framed, message); err != nil {
		t.Fatalf("WriteTCPMessage returned error: %v", err)
	}
	decoded, err := ReadTCPMessage(&framed)
	if err != nil {
		t.Fatalf("ReadTCPMessage returned error: %v", err)
	}
	if !bytes.Equal(decoded, message) {
		t.Fatalf("decoded TCP message = %x, want %x", decoded, message)
	}

	for _, tc := range []struct {
		name   string
		packet []byte
	}{
		{"too short to be DNS", []byte{0x00, 0x02, 0x12, 0x34}},
		{"zero length", []byte{0x00, 0x00}},
		{"exceeds max packet", []byte{0x10, 0x01}},
		{"truncated body", []byte{0x00, 0x10, 0x01, 0x02}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			if _, err := ReadTCPMessage(bytes.NewReader(tc.packet)); err == nil {
				t.Fatalf("ReadTCPMessage accepted %x", tc.packet)
			}
		})
	}
	if _, err := ReadTCPMessage(bytes.NewReader(nil)); err == nil {
		t.Fatal("ReadTCPMessage accepted missing length prefix")
	}

	var sink bytes.Buffer
	if err := WriteTCPMessage(&sink, make([]byte, HeaderSize-1)); err == nil {
		t.Fatal("WriteTCPMessage accepted short message")
	}
	if err := WriteTCPMessage(&sink, make([]byte, MaxPacketSize+1)); err == nil {
		t.Fatal("WriteTCPMessage accepted oversize message")
	}
	if err := WriteTCPMessage(errorWriter{}, message); err == nil {
		t.Fatal("WriteTCPMessage swallowed writer error")
	}
	if _, err := ReadTCPMessage(errorReader{}); err == nil {
		t.Fatal("ReadTCPMessage swallowed reader error")
	}
}

type errorWriter struct{}

func (errorWriter) Write([]byte) (int, error) { return 0, io.ErrClosedPipe }

type errorReader struct{}

func (errorReader) Read([]byte) (int, error) { return 0, io.ErrClosedPipe }
