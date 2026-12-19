package registrar_test

import (
	"encoding/json"
	"fmt"
	"io"
	"math"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"github.com/MBanucu/phone-router/agent/registrar"
)

const schemaDocumentPath = "../../docs/registrar-api.openapi.json"

func TestRegistrarRejectsNonJSONMediaTypes(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})

	invalid := []string{
		"application/jsonp",
		"application/json-patch+json",
		"text/json",
		"application/json; charset=latin1",
		"application/json; charset=utf-8; boundary=x",
		"application/json; charset",
	}
	for index, contentType := range invalid {
		request := fixture.newRequest(
			t, "POST", "/api/register", "Bearer "+testAPIKey, contentType,
			`{"name":"site.dir","origin":"127.0.0.1:8080"}`)
		response, err := fixture.client.Do(request)
		if err != nil {
			t.Fatalf("case %d (%q): request: %v", index, contentType, err)
		}
		response.Body.Close()
		if response.StatusCode != http.StatusUnsupportedMediaType {
			t.Fatalf("case %d (%q): status = %d, want 415", index, contentType, response.StatusCode)
		}
	}

	duplicate := fixture.newRequest(
		t, "POST", "/api/register", "Bearer "+testAPIKey, "application/json",
		`{"name":"site.dir","origin":"127.0.0.1:8080"}`)
	duplicate.Header.Add("Content-Type", "application/json")
	response, err := fixture.client.Do(duplicate)
	if err != nil {
		t.Fatalf("duplicate content type request: %v", err)
	}
	response.Body.Close()
	if response.StatusCode != http.StatusUnsupportedMediaType {
		t.Fatalf("duplicate Content-Type status = %d, want 415", response.StatusCode)
	}

	valid := []string{"application/json", "Application/JSON", "application/json; charset=utf-8"}
	for index, contentType := range valid {
		body := `{"name":"site-` + string(rune('a'+index)) + `.dir","origin":"127.0.0.1:8080"}`
		request := fixture.newRequest(
			t, "POST", "/api/register", "Bearer "+testAPIKey, contentType, body)
		created, err := fixture.client.Do(request)
		if err != nil {
			t.Fatalf("valid case %d (%q): request: %v", index, contentType, err)
		}
		created.Body.Close()
		if created.StatusCode != http.StatusCreated {
			t.Fatalf("valid case %d (%q): status = %d, want 201", index, contentType, created.StatusCode)
		}
	}
}

func TestRegistrarAPISchemaMatchesProduction(t *testing.T) {
	document := loadOpenAPIDocument(t)
	if got := document["openapi"]; got != "3.1.0" {
		t.Fatalf("openapi version = %v, want 3.1.0", got)
	}
	if limits := objectField(t, document, "x-limits"); limits["maxBodyBytes"] != float64(4096) ||
		limits["defaultLeaseSeconds"] != float64(31536000) ||
		limits["maxActiveNames"] != float64(1024) ||
		limits["maxRecordedNames"] != float64(4096) ||
		limits["authFailureBudget"] != float64(4) ||
		limits["authRetryAfterSeconds"] != float64(30) ||
		limits["dnsRecordTTLSeconds"] != float64(60) {
		t.Fatalf("x-limits = %v do not match production bounds", limits)
	}
	if dns := objectField(t, document, "x-dns"); dns["interceptedHostname"] != "configured registrar hostname" ||
		dns["answerAddress"] != "127.0.0.1" {
		t.Fatalf("x-dns = %v does not describe production DNS interception", dns)
	}

	paths := objectField(t, document, "paths")
	expectedPaths := map[string]map[string][]string{
		"/api/register": {"post": {"201", "400", "401", "405", "409", "413", "415", "421", "429", "502", "503"}},
		"/api/renew":    {"post": {"200", "400", "401", "404", "405", "413", "415", "421", "429", "502"}},
		"/api/delete":   {"post": {"200", "400", "401", "404", "405", "413", "415", "421", "429", "502"}},
	}
	if len(paths) != len(expectedPaths) {
		t.Fatalf("schema paths = %v, want exactly %v", keys(paths), keys(expectedPaths))
	}
	for path, methods := range expectedPaths {
		pathItem, ok := paths[path].(map[string]any)
		if !ok {
			t.Fatalf("schema path %s missing or not an object", path)
		}
		operation, ok := pathItem["post"].(map[string]any)
		if !ok {
			t.Fatalf("schema path %s missing POST", path)
		}
		for _, method := range keys(methods) {
			if method != "post" {
				t.Fatalf("schema path %s has unexpected method %s", path, method)
			}
		}
		responses := objectField(t, operation, "responses")
		for _, status := range methods["post"] {
			if _, ok := responses[status]; !ok {
				t.Fatalf("schema %s POST missing response status %s", path, status)
			}
		}
		example := requestExample(t, operation)
		if err := validateSchemaValue(document, requestSchema(document, operation), example); err != nil {
			t.Fatalf("schema %s request example invalid: %v", path, err)
		}
	}

	fixture := newFixture(t, registrar.Options{})
	register := operationFor(t, document, "/api/register")
	renew := operationFor(t, document, "/api/renew")
	deleteOperation := operationFor(t, document, "/api/delete")

	registerBody := exampleJSON(t, register)
	response, body := fixtureRequest(
		t, fixture, "POST", "/api/register", "Bearer "+testAPIKey, "application/json", registerBody)
	if response.StatusCode != http.StatusCreated {
		t.Fatalf("register status = %d, want 201; body=%s", response.StatusCode, body)
	}
	validateResponse(t, document, register, "201", response, body)

	response, body = fixtureRequest(
		t, fixture, "POST", "/api/renew", "Bearer "+testAPIKey, "application/json", exampleJSON(t, renew))
	if response.StatusCode != http.StatusOK {
		t.Fatalf("renew status = %d, want 200; body=%s", response.StatusCode, body)
	}
	validateResponse(t, document, renew, "200", response, body)

	response, body = fixtureRequest(
		t, fixture, "POST", "/api/delete", "Bearer "+testAPIKey, "application/json", exampleJSON(t, deleteOperation))
	if response.StatusCode != http.StatusOK {
		t.Fatalf("delete status = %d, want 200; body=%s", response.StatusCode, body)
	}
	validateResponse(t, document, deleteOperation, "200", response, body)

	assertProductionError := func(name string, operation map[string]any, status string, request *http.Request) {
		t.Helper()
		result, err := fixture.client.Do(request)
		if err != nil {
			t.Fatalf("%s: request: %v", name, err)
		}
		defer result.Body.Close()
		var payload map[string]any
		if err := json.NewDecoder(result.Body).Decode(&payload); err != nil {
			t.Fatalf("%s: decode error body: %v", name, err)
		}
		if got := statusCode(result); got != status {
			t.Fatalf("%s: status = %s, want %s", name, got, status)
		}
		schema := responseSchema(document, operation, status)
		if err := validateSchemaValue(document, schema, payload); err != nil {
			t.Fatalf("%s: response violates documented schema: %v", name, err)
		}
	}

	wrongHost := fixture.newRequest(
		t, "POST", "/api/register", "Bearer "+testAPIKey, "application/json", registerBody)
	wrongHost.Host = "evil.example"
	assertProductionError("wrong host", register, "421", wrongHost)

	assertProductionError("missing auth", register, "401",
		fixture.newRequest(t, "POST", "/api/register", "", "application/json", registerBody))
	assertProductionError("wrong method", register, "405",
		fixture.newRequest(t, "GET", "/api/register", "Bearer "+testAPIKey, "", ""))
	assertProductionError("malformed body", register, "400",
		fixture.newRequest(t, "POST", "/api/register", "Bearer "+testAPIKey, "application/json", `{"name":`))
	assertProductionError("oversized body", register, "413",
		fixture.newRequest(t, "POST", "/api/register", "Bearer "+testAPIKey, "application/json",
			`{"name":"site.dir","origin":"127.0.0.1:8080","pad":"`+strings.Repeat("x", 5000)+`"}`))
	assertProductionError("renew missing", renew, "404",
		fixture.newRequest(t, "POST", "/api/renew", "Bearer "+testAPIKey, "application/json",
			`{"name":"missing.dir"}`))

	fixture.declarer.setError(os.ErrPermission)
	assertProductionError("directory failed", register, "502",
		fixture.newRequest(t, "POST", "/api/register", "Bearer "+testAPIKey, "application/json",
			`{"name":"other.dir","origin":"127.0.0.1:8080"}`))
	fixture.declarer.setError(nil)
	if response, body := fixtureRequest(
		t, fixture, "POST", "/api/register", "Bearer "+testAPIKey, "application/json", registerBody); response.StatusCode != http.StatusCreated {
		t.Fatalf("re-register status = %d, want 201; body=%s", response.StatusCode, body)
	}
	response, _ = fixtureRequest(
		t, fixture, "POST", "/api/register", "Bearer "+testAPIKey, "application/json", registerBody)
	if response.StatusCode != http.StatusConflict {
		t.Fatalf("duplicate register status = %d, want 409", response.StatusCode)
	}
}

func fixtureRequest(
	t *testing.T,
	fixture *fixture,
	method, path, auth, contentType, body string) (*http.Response, string) {
	t.Helper()
	request := fixture.newRequest(t, method, path, auth, contentType, body)
	response, err := fixture.client.Do(request)
	if err != nil {
		t.Fatalf("http request %s %s: %v", method, path, err)
	}
	defer response.Body.Close()
	payload, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read response body: %v", err)
	}
	return response, string(payload)
}

func operationFor(t *testing.T, document map[string]any, path string) map[string]any {
	t.Helper()
	paths := objectField(t, document, "paths")
	pathItem, ok := paths[path].(map[string]any)
	if !ok {
		t.Fatalf("schema path %s missing", path)
	}
	operation, ok := pathItem["post"].(map[string]any)
	if !ok {
		t.Fatalf("schema path %s has no post operation", path)
	}
	return operation
}

func loadOpenAPIDocument(t *testing.T) map[string]any {
	t.Helper()
	data, err := os.ReadFile(filepath.Clean(schemaDocumentPath))
	if err != nil {
		t.Fatalf("read registrar API schema %s: %v", schemaDocumentPath, err)
	}
	var document map[string]any
	if err := json.Unmarshal(data, &document); err != nil {
		t.Fatalf("parse registrar API schema: %v", err)
	}
	return document
}

func objectField(t *testing.T, parent map[string]any, field string) map[string]any {
	t.Helper()
	value, ok := parent[field].(map[string]any)
	if !ok {
		t.Fatalf("field %q is missing or not an object", field)
	}
	return value
}

func keys[T any](values map[string]T) []string {
	names := make([]string, 0, len(values))
	for name := range values {
		names = append(names, name)
	}
	return names
}

func requestSchema(document, operation map[string]any) map[string]any {
	body := objectFieldByKey(operation, "requestBody")
	content := objectFieldByKey(body, "content")
	media := objectFieldByKey(content, "application/json")
	ref, _ := media["schema"].(map[string]any)
	return ref
}

func objectFieldByKey(parent map[string]any, key string) map[string]any {
	value, ok := parent[key].(map[string]any)
	if !ok {
		panic("missing object field " + key)
	}
	return value
}

func requestExample(t *testing.T, operation map[string]any) any {
	t.Helper()
	body := objectField(t, operation, "requestBody")
	content := objectField(t, body, "content")
	media, ok := content["application/json"].(map[string]any)
	if !ok {
		t.Fatal("request body has no application/json media type")
	}
	example, ok := media["example"]
	if !ok {
		t.Fatal("request body media type has no example")
	}
	return example
}

func exampleJSON(t *testing.T, operation map[string]any) string {
	t.Helper()
	data, err := json.Marshal(requestExample(t, operation))
	if err != nil {
		t.Fatalf("encode request example: %v", err)
	}
	return string(data)
}

func validateResponse(
	t *testing.T,
	document map[string]any,
	operation map[string]any,
	status string,
	response *http.Response,
	body string) {
	t.Helper()
	if contentType := response.Header.Get("Content-Type"); !strings.HasPrefix(contentType, "application/json") {
		t.Fatalf("response Content-Type = %q, want application/json", contentType)
	}
	var payload map[string]any
	if err := json.Unmarshal([]byte(body), &payload); err != nil {
		t.Fatalf("decode response %s: %v", body, err)
	}
	if err := validateSchemaValue(document, responseSchema(document, operation, status), payload); err != nil {
		t.Fatalf("response %s violates documented schema: %v", body, err)
	}
}

func responseSchema(document, operation map[string]any, status string) map[string]any {
	responses, _ := operation["responses"].(map[string]any)
	response, _ := responses[status].(map[string]any)
	if ref, ok := response["$ref"].(string); ok {
		resolved, _ := resolveReference(document, ref).(map[string]any)
		response = resolved
	}
	content, _ := response["content"].(map[string]any)
	media, _ := content["application/json"].(map[string]any)
	schema, _ := media["schema"].(map[string]any)
	return schema
}

func statusCode(response *http.Response) string {
	return strings.TrimSpace(strings.Split(response.Status, " ")[0])
}

func validateSchemaValue(document map[string]any, rawSchema any, value any) error {
	schema, ok := rawSchema.(map[string]any)
	if !ok {
		return errorf("schema is not an object: %T", rawSchema)
	}
	if ref, ok := schema["$ref"].(string); ok {
		resolved, ok := resolveReference(document, ref).(map[string]any)
		if !ok {
			return errorf("unresolved reference %s", ref)
		}
		schema = resolved
	}
	if expected, ok := schema["const"]; ok && !jsonEqual(expected, value) {
		return errorf("value %v does not equal const %v", value, expected)
	}
	if enum, ok := schema["enum"].([]any); ok && len(enum) > 0 {
		found := false
		for _, candidate := range enum {
			if jsonEqual(candidate, value) {
				found = true
				break
			}
		}
		if !found {
			return errorf("value %v not in enum %v", value, enum)
		}
	}
	schemaType, _ := schema["type"].(string)
	switch schemaType {
	case "object":
		object, ok := value.(map[string]any)
		if !ok {
			return errorf("value %T is not an object", value)
		}
		required, _ := schema["required"].([]any)
		for _, requiredField := range required {
			name, _ := requiredField.(string)
			if _, exists := object[name]; !exists {
				return errorf("object missing required field %q", name)
			}
		}
		properties, _ := schema["properties"].(map[string]any)
		for name, fieldValue := range object {
			fieldSchema, known := properties[name]
			if !known {
				if additional, ok := schema["additionalProperties"].(bool); ok && !additional {
					return errorf("object has undocumented field %q", name)
				}
				continue
			}
			if err := validateSchemaValue(document, fieldSchema, fieldValue); err != nil {
				return errorf("field %q: %v", name, err)
			}
		}
	case "string":
		text, ok := value.(string)
		if !ok {
			return errorf("value %T is not a string", value)
		}
		if minimum, ok := schema["minLength"].(float64); ok && float64(len(text)) < minimum {
			return errorf("string shorter than %v", minimum)
		}
		if maximum, ok := schema["maxLength"].(float64); ok && float64(len(text)) > maximum {
			return errorf("string longer than %v", maximum)
		}
		if pattern, ok := schema["pattern"].(string); ok {
			matched, err := regexp.MatchString(pattern, text)
			if err != nil {
				return errorf("invalid schema pattern %q: %v", pattern, err)
			}
			if !matched {
				return errorf("string %q does not match %q", text, pattern)
			}
		}
	case "integer":
		number, ok := value.(float64)
		if !ok || math.Trunc(number) != number {
			return errorf("value %v is not an integer", value)
		}
		if minimum, ok := schema["minimum"].(float64); ok && number < minimum {
			return errorf("integer %v below minimum %v", number, minimum)
		}
		if maximum, ok := schema["maximum"].(float64); ok && number > maximum {
			return errorf("integer %v above maximum %v", number, maximum)
		}
	case "boolean":
		if _, ok := value.(bool); !ok {
			return errorf("value %T is not a boolean", value)
		}
	case "":
		// No type constraint (for example a property documented only by description).
	default:
		return errorf("unsupported schema type %q", schemaType)
	}
	return nil
}

func resolveReference(document map[string]any, ref string) any {
	if !strings.HasPrefix(ref, "#/") {
		return nil
	}
	var current any = document
	for _, token := range strings.Split(strings.TrimPrefix(ref, "#/"), "/") {
		name := strings.ReplaceAll(strings.ReplaceAll(token, "~1", "/"), "~0", "~")
		object, ok := current.(map[string]any)
		if !ok {
			return nil
		}
		current, ok = object[name]
		if !ok {
			return nil
		}
	}
	return current
}

func jsonEqual(left, right any) bool {
	leftJSON, leftErr := json.Marshal(left)
	rightJSON, rightErr := json.Marshal(right)
	return leftErr == nil && rightErr == nil && string(leftJSON) == string(rightJSON)
}

type schemaValidationError string

func (e schemaValidationError) Error() string { return string(e) }

func errorf(format string, args ...any) error {
	return schemaValidationError(strings.TrimSpace(fmt.Sprintf(format, args...)))
}
