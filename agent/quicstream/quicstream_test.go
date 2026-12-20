package quicstream

import (
	"bytes"
	"io"
	"strings"
	"testing"
)

func TestEncodeHeaderWritesPRQ1WireFormat(t *testing.T) {
	dataHeader, err := EncodeHeader(TypeData, "demo.dir")
	if err != nil {
		t.Fatalf("EncodeHeader data: %v", err)
	}
	wantData := append([]byte{'P', 'R', 'Q', '1', 0x01, 0x00, 0x08}, []byte("demo.dir")...)
	if !bytes.Equal(dataHeader, wantData) {
		t.Fatalf("data header = %v, want %v", dataHeader, wantData)
	}

	probeHeader, err := EncodeHeader(TypeProbe, "ssh.dir")
	if err != nil {
		t.Fatalf("EncodeHeader probe: %v", err)
	}
	wantProbe := append([]byte{'P', 'R', 'Q', '1', 0x02, 0x00, 0x07}, []byte("ssh.dir")...)
	if !bytes.Equal(probeHeader, wantProbe) {
		t.Fatalf("probe header = %v, want %v", probeHeader, wantProbe)
	}
}

func TestReadHeaderRoundTripsDataAndProbeHeaders(t *testing.T) {
	for _, kind := range []StreamType{TypeData, TypeProbe} {
		encoded, err := EncodeHeader(kind, "herdr.example.dir")
		if err != nil {
			t.Fatalf("EncodeHeader(%v): %v", kind, err)
		}
		header, err := ReadHeader(bytes.NewReader(encoded))
		if err != nil {
			t.Fatalf("ReadHeader(%v): %v", kind, err)
		}
		if header.Type != kind || header.Name != "herdr.example.dir" {
			t.Fatalf("header = %+v, want type %v name herdr.example.dir", header, kind)
		}
	}
}

func TestEncodeHeaderAcceptsMaximumLengthName(t *testing.T) {
	name := strings.Repeat("a", 63) + "." + strings.Repeat("b", 63) + "." +
		strings.Repeat("c", 63) + "." + strings.Repeat("d", 63)
	if len(name) != MaxNameLength {
		t.Fatalf("test name length = %d, want %d", len(name), MaxNameLength)
	}
	encoded, err := EncodeHeader(TypeData, name)
	if err != nil {
		t.Fatalf("EncodeHeader(max name): %v", err)
	}
	if len(encoded) != MaxHeaderLength {
		t.Fatalf("encoded header length = %d, want %d", len(encoded), MaxHeaderLength)
	}
	header, err := ReadHeader(bytes.NewReader(encoded))
	if err != nil {
		t.Fatalf("ReadHeader(max name): %v", err)
	}
	if header.Name != name {
		t.Fatalf("header name length = %d, want %d", len(header.Name), len(name))
	}
}

func TestEncodeHeaderRejectsInvalidStreamTypeAndName(t *testing.T) {
	cases := []struct {
		name    string
		kind    StreamType
		service string
	}{
		{"unknown type", StreamType(0x03), "demo.dir"},
		{"zero type", StreamType(0x00), "demo.dir"},
		{"empty name", TypeData, ""},
		{"too long name", TypeData, strings.Repeat("a", MaxNameLength+1)},
		{"uppercase name", TypeData, "Demo.dir"},
		{"trailing dot", TypeData, "demo.dir."},
		{"empty label", TypeData, "demo..dir"},
		{"invalid character", TypeData, "demo_dir.dir"},
		{"leading hyphen", TypeData, "-demo.dir"},
		{"trailing hyphen", TypeData, "demo-.dir"},
		{"oversized label", TypeData, strings.Repeat("a", 64) + ".dir"},
		{"whitespace", TypeData, "demo .dir"},
		{"control character", TypeData, "demo\x00.dir"},
	}
	for _, testCase := range cases {
		t.Run(testCase.name, func(t *testing.T) {
			if _, err := EncodeHeader(testCase.kind, testCase.service); err == nil {
				t.Fatalf("EncodeHeader(%v, %q) succeeded, want error", testCase.kind, testCase.service)
			}
		})
	}
}

func TestReadHeaderRejectsMalformedInput(t *testing.T) {
	validName := []byte("demo.dir")
	cases := []struct {
		name string
		data []byte
	}{
		{"short prefix", []byte("PRQ")},
		{"bad magic", append([]byte("PRQ2\x01\x00\x08"), validName...)},
		{"unknown type", append([]byte("PRQ1\x03\x00\x08"), validName...)},
		{"zero length", []byte("PRQ1\x01\x00\x00")},
		{"length above 255", []byte("PRQ1\x01\x01\x00")},
		{"truncated name", []byte("PRQ1\x01\x00\x08demo")},
		{"uppercase name", append([]byte("PRQ1\x01\x00\x08"), []byte("Demo.dir")...)},
		{"trailing dot", append([]byte("PRQ1\x01\x00\x09"), []byte("demo.dir.")...)},
	}
	for _, testCase := range cases {
		t.Run(testCase.name, func(t *testing.T) {
			if _, err := ReadHeader(bytes.NewReader(testCase.data)); err == nil {
				t.Fatalf("ReadHeader(%q) succeeded, want error", testCase.data)
			}
		})
	}
}

func TestReadHeaderLeavesStreamPayloadUnread(t *testing.T) {
	encoded, err := EncodeHeader(TypeData, "demo.dir")
	if err != nil {
		t.Fatalf("EncodeHeader: %v", err)
	}
	payload := []byte("opaque client bytes")
	reader := bytes.NewReader(append(encoded, payload...))
	if _, err := ReadHeader(reader); err != nil {
		t.Fatalf("ReadHeader: %v", err)
	}
	remaining, err := io.ReadAll(reader)
	if err != nil {
		t.Fatalf("read remaining payload: %v", err)
	}
	if !bytes.Equal(remaining, payload) {
		t.Fatalf("remaining payload = %q, want %q", remaining, payload)
	}
}

func TestProbeStatusRoundTripsAndRejectsUnknownByte(t *testing.T) {
	for _, status := range []ProbeStatus{ProbeEstablished, ProbeFailed} {
		var buffer bytes.Buffer
		if err := WriteProbeStatus(&buffer, status); err != nil {
			t.Fatalf("WriteProbeStatus(%v): %v", status, err)
		}
		if buffer.Len() != 1 {
			t.Fatalf("probe status encoded length = %d, want 1", buffer.Len())
		}
		read, err := ReadProbeStatus(&buffer)
		if err != nil {
			t.Fatalf("ReadProbeStatus(%v): %v", status, err)
		}
		if read != status {
			t.Fatalf("read probe status = %v, want %v", read, status)
		}
	}

	var buffer bytes.Buffer
	if err := WriteProbeStatus(&buffer, ProbeStatus(0x02)); err == nil {
		t.Fatal("WriteProbeStatus(0x02) succeeded, want error")
	}

	if _, err := ReadProbeStatus(bytes.NewReader(nil)); err == nil {
		t.Fatal("ReadProbeStatus(empty) succeeded, want error")
	}
	if _, err := ReadProbeStatus(bytes.NewReader([]byte{0x02})); err == nil {
		t.Fatal("ReadProbeStatus(0x02) succeeded, want error")
	}
}
