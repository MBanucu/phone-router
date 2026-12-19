package client

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const leaseProtocolSchemaPath = "../../docs/on-demand-lease-protocol.schema.json"

func TestLeaseProtocolMessagesEncodeAndParseStrictly(t *testing.T) {
	rawRequest := `{"type":"lease.request","requestId":"req-1","service":"site.dir","deadline":1700000003000}`
	action, err := parseServerFrame([]byte(rawRequest))
	if err != nil {
		t.Fatalf("parse valid lease request: %v", err)
	}
	if action.leaseRequest == nil {
		t.Fatal("parsed lease request action is nil")
	}
	request := *action.leaseRequest
	want := leaseRequest{requestID: "req-1", service: "site.dir", deadline: 1700000003000}
	if request != want {
		t.Fatalf("parsed lease request = %+v, want %+v", request, want)
	}

	response, err := encodeLeaseResponse(
		request, "cloudflare-quick", "https://site.trycloudflare.com", 1, 1700000900000)
	if err != nil {
		t.Fatalf("encode lease response: %v", err)
	}
	wantResponse := `{"type":"lease.response","requestId":"req-1","service":"site.dir","provider":"cloudflare-quick","endpoint":"https://site.trycloudflare.com","generation":1,"expiresAt":1700000900000}`
	if string(response) != wantResponse {
		t.Fatalf("lease response = %s, want %s", response, wantResponse)
	}

	leaseError, err := encodeLeaseError(request, "unavailable", "lease not running")
	if err != nil {
		t.Fatalf("encode lease error: %v", err)
	}
	wantError := `{"type":"lease.error","requestId":"req-1","service":"site.dir","code":"unavailable","reason":"lease not running"}`
	if string(leaseError) != wantError {
		t.Fatalf("lease error = %s, want %s", leaseError, wantError)
	}
}

func TestLeaseRequestRejectsMalformedFrames(t *testing.T) {
	invalid := []string{
		`{"type":"lease.request","requestId":"req-1","service":"site.dir","deadline":0}`,
		`{"type":"lease.request","requestId":"req-1","service":"site.dir","deadline":-1}`,
		`{"type":"lease.request","requestId":"req-1","service":"site.dir"}`,
		`{"type":"lease.request","requestId":"req-1","service":"site.dir","deadline":1,"extra":true}`,
		`{"type":"lease.request","requestId":"","service":"site.dir","deadline":1}`,
		`{"type":"lease.request","requestId":"req 1","service":"site.dir","deadline":1}`,
		`{"type":"lease.request","requestId":"req-1","service":" bad","deadline":1}`,
		`{"type":"lease.request","requestId":"req-1","service":"site.dir","deadline":"soon"}`,
		`{"type":"command","requestId":"req-1","service":"site.dir","deadline":1}`,
		`{"type":"lease.request","requestId":"req-1","service":"site.dir","deadline":1} trailing`,
	}
	for index, frame := range invalid {
		if _, err := parseServerFrame([]byte(frame)); err == nil {
			t.Fatalf("case %d: malformed lease request %s was accepted", index, frame)
		}
	}
}

func TestLeaseResponseAndErrorEncodingRejectsInvalidFields(t *testing.T) {
	request := leaseRequest{requestID: "req-1", service: "site.dir", deadline: 1700000003000}
	if _, err := encodeLeaseResponse(request, "auto", "https://site.example", 1, 10); err == nil {
		t.Fatal("auto provider must be rejected")
	}
	if _, err := encodeLeaseResponse(request, "pinggy", "tcp://site.pinggy.link", 1, 10); err == nil {
		t.Fatal("tcp endpoint without port must be rejected")
	}
	if _, err := encodeLeaseResponse(request, "pinggy", "https://site.example", 0, 10); err == nil {
		t.Fatal("zero generation must be rejected")
	}
	if _, err := encodeLeaseResponse(request, "pinggy", "https://site.example", 1, 0); err == nil {
		t.Fatal("zero expiresAt must be rejected")
	}
	for _, code := range []string{"", " ", "bad\ncode", strings.Repeat("x", 65)} {
		if _, err := encodeLeaseError(request, code, "reason"); err == nil {
			t.Fatalf("code %q must be rejected", code)
		}
	}
	for _, reason := range []string{"", " ", "bad\treason", strings.Repeat("x", 257)} {
		if _, err := encodeLeaseError(request, "unavailable", reason); err == nil {
			t.Fatalf("reason %q must be rejected", reason)
		}
	}
}

func TestLeaseProtocolSchemaContractMatchesProduction(t *testing.T) {
	data, err := os.ReadFile(filepath.Clean(leaseProtocolSchemaPath))
	if err != nil {
		t.Fatalf("read lease protocol schema %s: %v", leaseProtocolSchemaPath, err)
	}
	var document map[string]any
	if err := json.Unmarshal(data, &document); err != nil {
		t.Fatalf("parse lease protocol schema: %v", err)
	}
	if document["$schema"] != "https://json-schema.org/draft/2020-12/schema" {
		t.Fatalf("$schema = %v", document["$schema"])
	}
	defs, ok := document["$defs"].(map[string]any)
	if !ok || len(defs) != 3 {
		t.Fatalf("$defs = %v, want request/response/error", document["$defs"])
	}
	for _, name := range []string{"leaseRequest", "leaseResponse", "leaseError"} {
		definition, ok := defs[name].(map[string]any)
		if !ok {
			t.Fatalf("missing definition %s", name)
		}
		if additional, ok := definition["additionalProperties"].(bool); !ok || additional {
			t.Fatalf("definition %s must set additionalProperties false", name)
		}
	}
	limits, ok := document["x-limits"].(map[string]any)
	if !ok {
		t.Fatal("missing x-limits metadata")
	}
	if limits["maxIdentifierBytes"] != float64(maxLeaseIdentifierBytes) ||
		limits["maxServiceBytes"] != float64(maxLeaseServiceBytes) ||
		limits["maxCodeBytes"] != float64(maxLeaseCodeBytes) ||
		limits["maxReasonBytes"] != float64(maxLeaseReasonBytes) ||
		limits["minGeneration"] != float64(1) ||
		limits["minDeadline"] != float64(1) ||
		limits["minExpiresAt"] != float64(1) {
		t.Fatalf("x-limits = %v does not match production bounds", limits)
	}
	examples, ok := document["examples"].([]any)
	if !ok || len(examples) != 3 {
		t.Fatalf("examples = %v, want three documented message examples", document["examples"])
	}
	for index, rawExample := range examples {
		encoded, err := json.Marshal(rawExample)
		if err != nil {
			t.Fatalf("encode example %d: %v", index, err)
		}
		fields, ok := rawExample.(map[string]any)
		if !ok {
			t.Fatalf("example %d is not an object", index)
		}
		messageType, _ := fields["type"].(string)
		switch messageType {
		case "lease.request":
			if _, err := parseServerFrame(encoded); err != nil {
				t.Fatalf("request example %d is invalid: %v", index, err)
			}
		case "lease.response":
			request := leaseRequest{requestID: fields["requestId"].(string), service: fields["service"].(string), deadline: 1}
			response, err := encodeLeaseResponse(
				request,
				fields["provider"].(string),
				fields["endpoint"].(string),
				int64(fields["generation"].(float64)),
				int64(fields["expiresAt"].(float64)),
			)
			if err != nil {
				t.Fatalf("response example %d is invalid: %v", index, err)
			}
			var got, want map[string]any
			if err := json.Unmarshal(response, &got); err != nil {
				t.Fatalf("decode response example %d: %v", index, err)
			}
			if err := json.Unmarshal(encoded, &want); err != nil {
				t.Fatalf("decode documented response example %d: %v", index, err)
			}
			if !jsonObjectsEqual(got, want) {
				t.Fatalf("response example %d = %v, production encodes %v", index, want, got)
			}
		case "lease.error":
			request := leaseRequest{requestID: fields["requestId"].(string), service: fields["service"].(string), deadline: 1}
			failure, err := encodeLeaseError(request, fields["code"].(string), fields["reason"].(string))
			if err != nil {
				t.Fatalf("error example %d is invalid: %v", index, err)
			}
			var got, want map[string]any
			if err := json.Unmarshal(failure, &got); err != nil {
				t.Fatalf("decode error example %d: %v", index, err)
			}
			if err := json.Unmarshal(encoded, &want); err != nil {
				t.Fatalf("decode documented error example %d: %v", index, err)
			}
			if !jsonObjectsEqual(got, want) {
				t.Fatalf("error example %d = %v, production encodes %v", index, want, got)
			}
		default:
			t.Fatalf("example %d has unknown type %q", index, messageType)
		}
	}
}

func jsonObjectsEqual(left, right map[string]any) bool {
	leftJSON, _ := json.Marshal(left)
	rightJSON, _ := json.Marshal(right)
	return string(leftJSON) == string(rightJSON)
}
