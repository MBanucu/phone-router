package registrar_test

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/MBanucu/phone-router/agent/config"
	"github.com/MBanucu/phone-router/agent/registrar"
)

const testRegistrarHost = "domain-register.dir"
const testAPIKey = "registrar-secret-key"

type recordedCall struct {
	action  string
	request registrar.DeclarationRequest
	name    string
	gen     int64
}

type fakeDeclarer struct {
	mu    sync.Mutex
	calls []recordedCall
	err   error
}

func (f *fakeDeclarer) Register(
	_ context.Context,
	request registrar.DeclarationRequest) (registrar.Declaration, error) {
	f.record(recordedCall{action: "register", request: request})
	if failure := f.failure(); failure != nil {
		return registrar.Declaration{}, failure
	}
	return registrar.Declaration{
		Name:       request.Name,
		Origin:     request.Origin,
		Generation: request.Generation,
		ExpiresAt:  request.Generation * 1000,
	}, nil
}

func (f *fakeDeclarer) Renew(
	_ context.Context,
	request registrar.DeclarationRequest) (registrar.Declaration, error) {
	f.record(recordedCall{action: "renew", request: request})
	if failure := f.failure(); failure != nil {
		return registrar.Declaration{}, failure
	}
	return registrar.Declaration{
		Name:       request.Name,
		Generation: request.Generation,
		ExpiresAt:  request.Generation * 1000,
	}, nil
}

func (f *fakeDeclarer) Delete(_ context.Context, name string, generation int64) error {
	f.record(recordedCall{action: "delete", name: name, gen: generation})
	return f.failure()
}

func (f *fakeDeclarer) record(call recordedCall) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.calls = append(f.calls, call)
}

func (f *fakeDeclarer) failure() error {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.err
}

func (f *fakeDeclarer) setError(err error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.err = err
}

func (f *fakeDeclarer) snapshot() []recordedCall {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]recordedCall(nil), f.calls...)
}

type fakeClock struct {
	mu  sync.Mutex
	now time.Time
}

func newFakeClock() *fakeClock {
	return &fakeClock{now: time.Unix(1700000000, 0)}
}

func (c *fakeClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

func (c *fakeClock) Advance(duration time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.now = c.now.Add(duration)
}

type fixture struct {
	server   *registrar.Server
	declarer *fakeDeclarer
	clock    *fakeClock
	apiBase  string
	apiAddr  string
	dnsAddr  string
	client   *http.Client
}

func freePort(t *testing.T) int {
	t.Helper()
	for attempt := 0; attempt < 100; attempt++ {
		tcp, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatalf("reserve tcp port: %v", err)
		}
		port := tcp.Addr().(*net.TCPAddr).Port
		if err := tcp.Close(); err != nil {
			t.Fatalf("close tcp reservation: %v", err)
		}
		udp, err := net.ListenPacket("udp", "127.0.0.1:"+strconv.Itoa(port))
		if err != nil {
			continue
		}
		_ = udp.Close()
		return port
	}
	t.Fatal("cannot reserve a loopback udp+tcp port")
	return 0
}

func newFixture(t *testing.T, opts registrar.Options) *fixture {
	t.Helper()
	clock := newFakeClock()
	if opts.Clock == nil {
		opts.Clock = clock.Now
	}
	if opts.SweepInterval == 0 {
		opts.SweepInterval = time.Hour
	}
	apiPort := freePort(t)
	dnsPort := freePort(t)
	apiAddr := "127.0.0.1:" + strconv.Itoa(apiPort)
	dnsAddr := "127.0.0.1:" + strconv.Itoa(dnsPort)
	declarer := &fakeDeclarer{}
	server, err := registrar.New(
		registrar.Config{
			Hostname:  testRegistrarHost,
			DNSListen: dnsAddr,
			APIListen: apiAddr,
			APIKey:    config.Token(testAPIKey),
		},
		declarer,
		opts,
	)
	if err != nil {
		t.Fatalf("registrar.New returned error: %v", err)
	}
	if err := server.Start(context.Background()); err != nil {
		t.Fatalf("registrar.Start returned error: %v", err)
	}
	t.Cleanup(func() {
		if err := server.Close(); err != nil {
			t.Errorf("registrar.Close returned error: %v", err)
		}
	})
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, _ string) (net.Conn, error) {
			var dialer net.Dialer
			return dialer.DialContext(ctx, network, apiAddr)
		},
	}
	return &fixture{
		server:   server,
		declarer: declarer,
		clock:    clock,
		apiBase:  "http://" + testRegistrarHost + ":" + strconv.Itoa(apiPort),
		apiAddr:  apiAddr,
		dnsAddr:  dnsAddr,
		client:   &http.Client{Timeout: 2 * time.Second, Transport: transport},
	}
}

func (f *fixture) request(t *testing.T, method, path, body string) (*http.Response, string) {
	t.Helper()
	request := f.newRequest(t, method, path, "Bearer "+testAPIKey, "application/json", body)
	response, err := f.client.Do(request)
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

func (f *fixture) newRequest(
	t *testing.T,
	method, path, auth, contentType, body string) *http.Request {
	t.Helper()
	request, err := http.NewRequest(method, f.apiBase+path, strings.NewReader(body))
	if err != nil {
		t.Fatalf("new request: %v", err)
	}
	if auth != "" {
		request.Header.Set("Authorization", auth)
	}
	if contentType != "" {
		request.Header.Set("Content-Type", contentType)
	}
	return request
}

func TestDNSInterceptsRegistrarHostnameOnly(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})

	response := exchangeUDP(t, fixture.dnsAddr, dnsQuery(0x1234, "Domain-Register.DIR", typeA))
	if rcode(response) != 0 {
		t.Fatalf("rcode = %d, want 0", rcode(response))
	}
	addresses := answerIPv4s(t, response)
	if len(addresses) != 1 || addresses[0] != "127.0.0.1" {
		t.Fatalf("A answers = %v, want [127.0.0.1]", addresses)
	}

	aaaa := exchangeUDP(t, fixture.dnsAddr, dnsQuery(0x1235, testRegistrarHost, typeAAAA))
	if rcode(aaaa) != 0 || len(answerIPv4s(t, aaaa)) != 0 {
		t.Fatalf("AAAA response = %x, want NOERROR with no A answers", aaaa)
	}

	other := exchangeUDP(t, fixture.dnsAddr, dnsQuery(0x1236, "example.com", typeA))
	if rcode(other) != 5 {
		t.Fatalf("unrelated rcode = %d, want REFUSED(5)", rcode(other))
	}

	tcpResponse := exchangeTCP(t, fixture.dnsAddr, dnsQuery(0x1237, testRegistrarHost, typeA))
	if got := answerIPv4s(t, tcpResponse); len(got) != 1 || got[0] != "127.0.0.1" {
		t.Fatalf("TCP A answers = %v, want [127.0.0.1]", got)
	}
}

func TestDNSRejectsMalformedQueriesFailClosed(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})

	checked := exchangeUDP(t, fixture.dnsAddr, dnsQuery(0x1234, "example.com", typeA)[:5])
	if len(checked) < 12 {
		t.Fatalf("FORMERR response too short: %x", checked)
	}
	if rcode(checked) != 1 {
		t.Fatalf("truncated query rcode = %d, want FORMERR(1)", rcode(checked))
	}

	multiple := dnsQuery(0x1235, testRegistrarHost, typeA)
	multiple[5] = 2
	if got := exchangeUDP(t, fixture.dnsAddr, multiple); rcode(got) != 1 {
		t.Fatalf("QDCOUNT=2 rcode = %d, want FORMERR(1)", rcode(got))
	}
}

func TestDNSRejectsControlAndDotBytesInQuestionLabelFailClosed(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})

	control := dnsQuery(0x1238, testRegistrarHost, typeA)
	control[13] = 0x01
	if got := exchangeUDP(t, fixture.dnsAddr, control); rcode(got) != 1 {
		t.Fatalf("control-byte label rcode = %d, want FORMERR(1)", rcode(got))
	}
	dot := dnsQuery(0x1239, testRegistrarHost, typeA)
	dot[13] = '.'
	if got := exchangeUDP(t, fixture.dnsAddr, dot); rcode(got) != 1 {
		t.Fatalf("dot-in-label rcode = %d, want FORMERR(1)", rcode(got))
	}
}

func TestRegisterRenewDeleteDriveDeclarerAndLifecycle(t *testing.T) {
	fixture := newFixture(t, registrar.Options{LeaseDuration: time.Minute})

	response, body := fixture.request(
		t, "POST", "/api/register", `{"name":"site.dir","origin":"127.0.0.1:8080"}`)
	if response.StatusCode != 201 {
		t.Fatalf("register status = %d, want 201; body=%s", response.StatusCode, body)
	}
	declared := decodeDeclaration(t, body)
	if declared["name"] != "site.dir" || declared["generation"] != float64(1) {
		t.Fatalf("register body = %s", body)
	}
	if declared["origin"] != "127.0.0.1:8080" {
		t.Fatalf("register origin = %v", declared["origin"])
	}

	calls := fixture.declarer.snapshot()
	if len(calls) != 1 || calls[0].action != "register" ||
		calls[0].request.Origin != "127.0.0.1:8080" || calls[0].request.TTLSeconds != 60 {
		t.Fatalf("register declaration calls = %+v", calls)
	}

	duplicate, _ := fixture.request(
		t, "POST", "/api/register", `{"name":"site.dir","origin":"127.0.0.1:8081"}`)
	if duplicate.StatusCode != 409 {
		t.Fatalf("duplicate register status = %d, want 409", duplicate.StatusCode)
	}

	fixture.clock.Advance(30 * time.Second)
	renewed, renewalBody := fixture.request(t, "POST", "/api/renew", `{"name":"site.dir"}`)
	if renewed.StatusCode != 200 {
		t.Fatalf("renew status = %d, want 200; body=%s", renewed.StatusCode, renewalBody)
	}
	if decodeDeclaration(t, renewalBody)["generation"] != float64(1) {
		t.Fatalf("renew body = %s", renewalBody)
	}

	deleted, deleteBody := fixture.request(t, "POST", "/api/delete", `{"name":"site.dir"}`)
	if deleted.StatusCode != 200 || !strings.Contains(deleteBody, `"deleted":true`) {
		t.Fatalf("delete status=%d body=%s", deleted.StatusCode, deleteBody)
	}
	missing, _ := fixture.request(t, "POST", "/api/renew", `{"name":"site.dir"}`)
	if missing.StatusCode != 404 {
		t.Fatalf("renew deleted status = %d, want 404", missing.StatusCode)
	}
	again, _ := fixture.request(
		t, "POST", "/api/register", `{"name":"site.dir","origin":"127.0.0.1:8080"}`)
	if again.StatusCode != 201 {
		t.Fatalf("re-register status = %d, want 201", again.StatusCode)
	}
	calls = fixture.declarer.snapshot()
	if last := calls[len(calls)-1]; last.request.Generation != 2 {
		t.Fatalf("re-register generation = %d, want 2", last.request.Generation)
	}
}

func TestDefaultRegistrationUsesOneYearLease(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})

	response, body := fixture.request(
		t, "POST", "/api/register", `{"name":"demo.dir","origin":"127.0.0.1:8080"}`)
	if response.StatusCode != 201 {
		t.Fatalf("register status = %d, want 201; body=%s", response.StatusCode, body)
	}
	calls := fixture.declarer.snapshot()
	if len(calls) != 1 || calls[0].request.TTLSeconds != 31536000 {
		t.Fatalf("register declaration calls = %+v, want TTLSeconds 31536000", calls)
	}
	wantExpiry := fixture.clock.Now().Add(31536000 * time.Second).UnixMilli()
	if got := int64(decodeDeclaration(t, body)["expiresAt"].(float64)); got != wantExpiry {
		t.Fatalf("demo.dir expiresAt = %d, want %d", got, wantExpiry)
	}
}

func TestRegisterFailsClosedWhenDirectoryDeclarationFails(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})
	fixture.declarer.setError(errors.New("directory offline"))

	response, body := fixture.request(
		t, "POST", "/api/register", `{"name":"site.dir","origin":"127.0.0.1:8080"}`)
	if response.StatusCode != 502 {
		t.Fatalf("register status = %d, want 502; body=%s", response.StatusCode, body)
	}
	if strings.Contains(body, "directory offline") {
		t.Fatalf("body leaked upstream error: %s", body)
	}
	fixture.declarer.setError(nil)
	ok, okBody := fixture.request(
		t, "POST", "/api/register", `{"name":"site.dir","origin":"127.0.0.1:8080"}`)
	if ok.StatusCode != 201 || decodeDeclaration(t, okBody)["generation"] != float64(1) {
		t.Fatalf("retry status=%d body=%s", ok.StatusCode, okBody)
	}
}

func TestExpiredRegistrationIsWithdrawnAndCannotRenew(t *testing.T) {
	fixture := newFixture(t, registrar.Options{LeaseDuration: time.Minute})
	response, _ := fixture.request(
		t, "POST", "/api/register", `{"name":"site.dir","origin":"127.0.0.1:8080"}`)
	if response.StatusCode != 201 {
		t.Fatalf("register status = %d", response.StatusCode)
	}
	fixture.clock.Advance(2 * time.Minute)

	if err := fixture.server.ExpireDue(context.Background()); err != nil {
		t.Fatalf("ExpireDue returned error: %v", err)
	}
	calls := fixture.declarer.snapshot()
	if len(calls) != 2 || calls[1].action != "delete" || calls[1].gen != 1 {
		t.Fatalf("expiry calls = %+v", calls)
	}
	renew, _ := fixture.request(t, "POST", "/api/renew", `{"name":"site.dir"}`)
	if renew.StatusCode != 404 {
		t.Fatalf("expired renew status = %d, want 404", renew.StatusCode)
	}
}

func TestRegistrarRejectsBadHostAuthAndMalformedRequests(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})

	wrongHost := fixture.newRequest(
		t, "POST", "/api/register", "Bearer "+testAPIKey, "application/json",
		`{"name":"site.dir","origin":"127.0.0.1:8080"}`)
	wrongHost.Host = "evil.example"
	hostResponse, err := fixture.client.Do(wrongHost)
	if err != nil {
		t.Fatalf("wrong host request: %v", err)
	}
	hostResponse.Body.Close()
	if hostResponse.StatusCode != 421 {
		t.Fatalf("wrong Host status = %d, want 421", hostResponse.StatusCode)
	}

	for _, tc := range []struct {
		name        string
		method      string
		path        string
		auth        string
		contentType string
		body        string
		status      int
	}{
		{"missing auth", "POST", "/api/register", "", "application/json", `{"name":"site.dir","origin":"127.0.0.1:8080"}`, 401},
		{"wrong auth", "POST", "/api/register", "Bearer wrong", "application/json", `{"name":"site.dir","origin":"127.0.0.1:8080"}`, 401},
		{"wrong method", "GET", "/api/register", "Bearer " + testAPIKey, "", "", 405},
		{"unknown path", "POST", "/api/other", "Bearer " + testAPIKey, "application/json", `{}`, 404},
		{"wrong content type", "POST", "/api/register", "Bearer " + testAPIKey, "text/plain", `{"name":"site.dir","origin":"127.0.0.1:8080"}`, 415},
		{"invalid json", "POST", "/api/register", "Bearer " + testAPIKey, "application/json", `{"name":`, 400},
		{"trailing json", "POST", "/api/register", "Bearer " + testAPIKey, "application/json", `{"name":"site.dir","origin":"127.0.0.1:8080"}{}`, 400},
		{"unknown field", "POST", "/api/register", "Bearer " + testAPIKey, "application/json", `{"name":"site.dir","origin":"127.0.0.1:8080","extra":1}`, 400},
		{"missing origin", "POST", "/api/register", "Bearer " + testAPIKey, "application/json", `{"name":"site.dir"}`, 400},
		{"bad name", "POST", "/api/register", "Bearer " + testAPIKey, "application/json", `{"name":"bad name","origin":"127.0.0.1:8080"}`, 400},
		{"bad origin", "POST", "/api/register", "Bearer " + testAPIKey, "application/json", `{"name":"site.dir","origin":"http://127.0.0.1:8080/path"}`, 400},
		{"renew missing name", "POST", "/api/renew", "Bearer " + testAPIKey, "application/json", `{}`, 400},
		{"delete unknown", "POST", "/api/delete", "Bearer " + testAPIKey, "application/json", `{"name":"missing.dir"}`, 404},
	} {
		t.Run(tc.name, func(t *testing.T) {
			request := fixture.newRequest(
				t, tc.method, tc.path, tc.auth, tc.contentType, tc.body)
			response, err := fixture.client.Do(request)
			if err != nil {
				t.Fatalf("http request: %v", err)
			}
			response.Body.Close()
			if response.StatusCode != tc.status {
				t.Fatalf("status = %d, want %d", response.StatusCode, tc.status)
			}
		})
	}

	oversized := `{"name":"site.dir","origin":"127.0.0.1:8080","pad":"` +
		strings.Repeat("x", 5000) + `"}`
	big, _ := fixture.request(t, "POST", "/api/register", oversized)
	if big.StatusCode != 413 {
		t.Fatalf("oversized status = %d, want 413", big.StatusCode)
	}
}

func TestFailedRegistrarAuthIsThrottledWhileValidKeyStillWorks(t *testing.T) {
	fixture := newFixture(t, registrar.Options{})
	attempt := func(auth string) *http.Response {
		request := fixture.newRequest(
			t, "POST", "/api/register", auth, "application/json",
			`{"name":"site.dir","origin":"127.0.0.1:8080"}`)
		response, err := fixture.client.Do(request)
		if err != nil {
			t.Fatalf("auth attempt: %v", err)
		}
		response.Body.Close()
		return response
	}
	for attemptIndex := 0; attemptIndex < 4; attemptIndex++ {
		if status := attempt("Bearer wrong").StatusCode; status != 401 {
			t.Fatalf("wrong attempt %d status = %d, want 401", attemptIndex, status)
		}
	}
	throttled := attempt("Bearer wrong")
	if throttled.StatusCode != 429 || throttled.Header.Get("Retry-After") == "" {
		t.Fatalf("throttled status=%d retry=%q, want 429 with Retry-After",
			throttled.StatusCode, throttled.Header.Get("Retry-After"))
	}
	if status := attempt("Bearer " + testAPIKey).StatusCode; status != 201 {
		t.Fatalf("valid key while throttled status = %d, want 201", status)
	}
}

func TestHTTPDeclarerSendsStrictActionsAndRejectsFailures(t *testing.T) {
	var seen struct {
		mu       sync.Mutex
		method   string
		path     string
		auth     string
		requests []map[string]any
	}
	responseBody := `{"name":"site.dir","origin":"127.0.0.1:8080","generation":1,"expiresAt":1700000900000}`
	status := http.StatusOK
	server := httptest.NewServer(http.HandlerFunc(func(writer http.ResponseWriter, request *http.Request) {
		seen.mu.Lock()
		defer seen.mu.Unlock()
		seen.method = request.Method
		seen.path = request.URL.Path
		seen.auth = request.Header.Get("Authorization")
		body := responseBody
		if request.URL.Path == "/_publish" && request.Method == "POST" {
			var fields map[string]any
			if err := json.NewDecoder(request.Body).Decode(&fields); err != nil {
				t.Errorf("decode publish request: %v", err)
			}
			seen.requests = append(seen.requests, fields)
			if fields["action"] == "delete" {
				body = `{"name":"site.dir","deleted":true}`
			}
		}
		writer.Header().Set("Content-Type", "application/json")
		writer.WriteHeader(status)
		if status == http.StatusOK && request.Method == "POST" {
			if _, err := io.WriteString(writer, body); err != nil {
				t.Errorf("write response: %v", err)
			}
		}
	}))
	t.Cleanup(server.Close)

	declarer, err := registrar.NewHTTPDeclarer(
		server.URL, config.Token("agent-token"), server.Client())
	if err != nil {
		t.Fatalf("NewHTTPDeclarer returned error: %v", err)
	}
	ctx := context.Background()
	declared, err := declarer.Register(ctx, registrar.DeclarationRequest{
		Name: "site.dir", Origin: "127.0.0.1:8080", Generation: 1, TTLSeconds: 60,
	})
	if err != nil {
		t.Fatalf("Register returned error: %v", err)
	}
	if declared.Generation != 1 || declared.ExpiresAt != 1700000900000 {
		t.Fatalf("declared = %+v", declared)
	}
	if _, err := declarer.Renew(ctx, registrar.DeclarationRequest{
		Name: "site.dir", Generation: 1, TTLSeconds: 60,
	}); err != nil {
		t.Fatalf("Renew returned error: %v", err)
	}
	if err := declarer.Delete(ctx, "site.dir", 1); err != nil {
		t.Fatalf("Delete returned error: %v", err)
	}
	seen.mu.Lock()
	if seen.method != "POST" || seen.path != "/_publish" || seen.auth != "Bearer agent-token" {
		t.Fatalf("directory saw method=%q path=%q auth=%q", seen.method, seen.path, seen.auth)
	}
	if len(seen.requests) != 3 || seen.requests[0]["action"] != "register" ||
		seen.requests[1]["action"] != "renew" || seen.requests[2]["action"] != "delete" {
		t.Fatalf("publish requests = %+v", seen.requests)
	}
	seen.mu.Unlock()

	status = http.StatusInternalServerError
	if _, err := declarer.Register(ctx, registrar.DeclarationRequest{
		Name: "site.dir", Origin: "127.0.0.1:8080", Generation: 1, TTLSeconds: 60,
	}); err == nil {
		t.Fatal("Register accepted HTTP 500")
	}
	status = http.StatusOK
	responseBody = `{"name":"other.dir","generation":1,"expiresAt":1700000900000}`
	if _, err := declarer.Register(ctx, registrar.DeclarationRequest{
		Name: "site.dir", Origin: "127.0.0.1:8080", Generation: 1, TTLSeconds: 60,
	}); err == nil {
		t.Fatal("Register accepted mismatched directory response")
	}
}

func TestServerRejectsInvalidConfiguration(t *testing.T) {
	cases := []registrar.Config{
		{Hostname: "", DNSListen: "127.0.0.1:5353", APIListen: "127.0.0.1:8080", APIKey: testAPIKey},
		{Hostname: "bad host", DNSListen: "127.0.0.1:5353", APIListen: "127.0.0.1:8080", APIKey: testAPIKey},
		{Hostname: testRegistrarHost, DNSListen: "0.0.0.0:5353", APIListen: "127.0.0.1:8080", APIKey: testAPIKey},
		{Hostname: testRegistrarHost, DNSListen: "127.0.0.1:0", APIListen: "127.0.0.1:8080", APIKey: testAPIKey},
		{Hostname: testRegistrarHost, DNSListen: "127.0.0.1:5353", APIListen: "127.0.0.1:8080", APIKey: ""},
	}
	for index, cfg := range cases {
		if _, err := registrar.New(cfg, &fakeDeclarer{}, registrar.Options{}); err == nil {
			t.Fatalf("case %d: New accepted invalid config %+v", index, cfg)
		}
	}
}

const (
	typeA    = 1
	typeAAAA = 28
)

func dnsQuery(id uint16, name string, qtype uint16) []byte {
	var out []byte
	out = binary.BigEndian.AppendUint16(out, id)
	out = binary.BigEndian.AppendUint16(out, 0x0100)
	out = binary.BigEndian.AppendUint16(out, 1)
	out = binary.BigEndian.AppendUint16(out, 0)
	out = binary.BigEndian.AppendUint16(out, 0)
	out = binary.BigEndian.AppendUint16(out, 0)
	for _, label := range strings.Split(strings.TrimSuffix(name, "."), ".") {
		out = append(out, byte(len(label)))
		out = append(out, label...)
	}
	out = append(out, 0)
	out = binary.BigEndian.AppendUint16(out, qtype)
	out = binary.BigEndian.AppendUint16(out, 1)
	return out
}

func exchangeUDP(t *testing.T, address string, query []byte) []byte {
	t.Helper()
	conn, err := net.DialTimeout("udp", address, time.Second)
	if err != nil {
		t.Fatalf("dial udp: %v", err)
	}
	defer conn.Close()
	if err := conn.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
		t.Fatalf("set udp deadline: %v", err)
	}
	if _, err := conn.Write(query); err != nil {
		t.Fatalf("write udp query: %v", err)
	}
	buf := make([]byte, 1024)
	n, err := conn.Read(buf)
	if err != nil {
		t.Fatalf("read udp response: %v", err)
	}
	return append([]byte(nil), buf[:n]...)
}

func exchangeTCP(t *testing.T, address string, query []byte) []byte {
	t.Helper()
	conn, err := net.DialTimeout("tcp", address, time.Second)
	if err != nil {
		t.Fatalf("dial tcp dns: %v", err)
	}
	defer conn.Close()
	if err := conn.SetDeadline(time.Now().Add(2 * time.Second)); err != nil {
		t.Fatalf("set tcp deadline: %v", err)
	}
	framed := binary.BigEndian.AppendUint16(nil, uint16(len(query)))
	framed = append(framed, query...)
	if _, err := conn.Write(framed); err != nil {
		t.Fatalf("write tcp query: %v", err)
	}
	var length [2]byte
	if _, err := io.ReadFull(conn, length[:]); err != nil {
		t.Fatalf("read tcp length: %v", err)
	}
	response := make([]byte, binary.BigEndian.Uint16(length[:]))
	if _, err := io.ReadFull(conn, response); err != nil {
		t.Fatalf("read tcp response: %v", err)
	}
	return response
}

func rcode(response []byte) int {
	if len(response) < 4 {
		return -1
	}
	return int(response[3] & 0x0f)
}

func answerIPv4s(t *testing.T, response []byte) []string {
	t.Helper()
	if len(response) < 12 {
		t.Fatalf("short dns response: %x", response)
	}
	answerCount := int(binary.BigEndian.Uint16(response[6:8]))
	offset := 12
	for offset < len(response) && response[offset] != 0 {
		if response[offset]&0xc0 != 0 {
			t.Fatalf("unexpected pointer in question: %x", response)
		}
		labelLength := int(response[offset])
		offset += 1 + labelLength
	}
	offset += 5
	var addresses []string
	for answerIndex := 0; answerIndex < answerCount; answerIndex++ {
		if offset+12 > len(response) {
			t.Fatalf("truncated answer: %x", response)
		}
		if response[offset]&0xc0 != 0xc0 {
			t.Fatalf("unexpected answer name in %x", response)
		}
		recordType := binary.BigEndian.Uint16(response[offset+2 : offset+4])
		recordClass := binary.BigEndian.Uint16(response[offset+4 : offset+6])
		rdLength := int(binary.BigEndian.Uint16(response[offset+10 : offset+12]))
		offset += 12
		if offset+rdLength > len(response) {
			t.Fatalf("truncated rdata: %x", response)
		}
		if recordType == typeA && recordClass == 1 && rdLength == 4 {
			addresses = append(addresses, net.IP(response[offset:offset+4]).String())
		}
		offset += rdLength
	}
	return addresses
}

func decodeDeclaration(t *testing.T, body string) map[string]any {
	t.Helper()
	var fields map[string]any
	if err := json.Unmarshal([]byte(body), &fields); err != nil {
		t.Fatalf("decode declaration %q: %v", body, err)
	}
	return fields
}
