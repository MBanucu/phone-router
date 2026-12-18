package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the ngrok MCP JSON-RPC/SSE client using fake transport responses. */
public final class NgrokMcpClientTest {
  private static final String FAKE_TOKEN = "ngrok_pat_fake_for_tests_only";
  private static final String SESSION_ID = "fake-session-id";
  private static final Instant NOW = Instant.parse("2026-12-18T19:42:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  public static void main(String[] args) throws Exception {
    handshakesInitializesWithBillingCycleArgsAndParsesOfficialSseReport();
    parsesStructuredContentAndTextReport();
    sseParserHandlesCommentsArraysAndLoneCarriageReturns();
    rejectsHttpErrorsJsonRpcErrorsAndMalformedPayloads();
    transportRequestToStringRedactsToken();
    rejectsInvalidHeaderText();
    System.out.println("PASS NgrokMcpClientTest");
  }

  private static void handshakesInitializesWithBillingCycleArgsAndParsesOfficialSseReport()
      throws Exception {
    FakeTransport transport = new FakeTransport();
    transport.responses.add(initializeResponse());
    transport.responses.add(new NgrokMcpTransport.Response(202, "text/plain", ""));
    String report =
        String.join(
            "\n",
            "period: 2026-12-01T00:00:00Z to 2026-12-18T19:42:00Z (whole hours)",
            "plan: Free",
            "meters:",
            "  - name: http_requests",
            "    used: 283",
            "    included: 20000",
            "  - name: data_transfer_out_bytes",
            "    used: 16537067",
            "    included: 1073741824");
    transport.responses.add(
        sseMessage(
            2L,
            Map.of(
                "content",
                List.of(Map.of("type", "text", "text", report)),
                "isError",
                false),
            "\r\n"));
    transport.responses.add(
        sseMessage(
            3L,
            Map.of(
                "structuredContent",
                Map.of(
                    "limits",
                    List.of(
                        Map.of("name", "http_requests", "limit", 20_000L, "usage", 283L),
                        Map.of(
                            "name",
                            "data_transfer_out_bytes",
                            "limit",
                            1_073_741_824L,
                            "usage",
                            16_537_067L),
                        Map.of(
                            "name", "tcp_connections", "limit", 5_000L, "usage", 0L)))),
            "\n"));

    NgrokAccountUsage usage = new NgrokMcpClient(transport, CLOCK).fetch("  " + FAKE_TOKEN + "\n");

    assertEquals(
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L), usage);
    assertEquals(4, transport.requests.size());
    assertInitializeRequest(transport.requests.get(0));
    assertInitializedNotification(transport.requests.get(1));
    assertToolRequest(
        transport.requests.get(2), "platform_get_usage", 2L, expectedUsageArguments());
    assertToolRequest(transport.requests.get(3), "platform_get_limits", 3L, Map.of());
    for (NgrokMcpTransport.Request request : transport.requests) {
      assertEquals(FAKE_TOKEN, request.token());
      assertEquals("application/json, text/event-stream", request.accept());
      assertEquals("https://mcp.ngrok.com/mcp", request.url());
    }
  }

  private static Map<String, Object> expectedUsageArguments() {
    return Map.of(
        "start_time",
        "2026-12-01T00:00:00Z",
        "end_time",
        "2026-12-18T19:42:00Z",
        "context",
        "Show my current monthly ngrok account usage and plan limits.");
  }

  private static void assertInitializeRequest(NgrokMcpTransport.Request request) {
    assertEquals(Optional.empty(), request.header("Mcp-Session-Id"));
    Map<?, ?> body = (Map<?, ?>) Json.parse(request.body());
    assertEquals("2.0", body.get("jsonrpc"));
    assertEquals(1L, body.get("id"));
    assertEquals("initialize", body.get("method"));
    Map<?, ?> params = (Map<?, ?>) body.get("params");
    assertEquals("2025-06-18", params.get("protocolVersion"));
    Map<?, ?> clientInfo = (Map<?, ?>) params.get("clientInfo");
    assertEquals("phone-router", clientInfo.get("name"));
  }

  private static void assertInitializedNotification(NgrokMcpTransport.Request request) {
    Map<?, ?> body = (Map<?, ?>) Json.parse(request.body());
    assertEquals("2.0", body.get("jsonrpc"));
    assertEquals("notifications/initialized", body.get("method"));
    assertEquals(false, body.containsKey("id"));
    assertEquals("2025-06-18", request.header("MCP-Protocol-Version").orElse(null));
    assertEquals(SESSION_ID, request.header("Mcp-Session-Id").orElse(null));
  }

  private static void assertToolRequest(
      NgrokMcpTransport.Request request,
      String tool,
      long id,
      Map<String, Object> arguments) {
    assertEquals("https://mcp.ngrok.com/mcp", request.url());
    assertEquals(FAKE_TOKEN, request.token());
    assertEquals("application/json, text/event-stream", request.accept());
    assertEquals("2025-06-18", request.header("MCP-Protocol-Version").orElse(null));
    assertEquals(SESSION_ID, request.header("Mcp-Session-Id").orElse(null));
    assertEquals("tools/call", request.header("Mcp-Method").orElse(null));
    assertEquals(tool, request.header("Mcp-Name").orElse(null));
    Map<?, ?> body = (Map<?, ?>) Json.parse(request.body());
    assertEquals("2.0", body.get("jsonrpc"));
    assertEquals(id, body.get("id"));
    assertEquals("tools/call", body.get("method"));
    Map<?, ?> params = (Map<?, ?>) body.get("params");
    assertEquals(tool, params.get("name"));
    assertEquals(arguments, params.get("arguments"));
  }

  private static void parsesStructuredContentAndTextReport() throws Exception {
    FakeTransport textTransport = new FakeTransport();
    textTransport.responses.add(initializeResponse());
    textTransport.responses.add(new NgrokMcpTransport.Response(202, "text/plain", ""));
    String report =
        String.join(
            "\n",
            "HTTP/s requests: 283 / 20,000",
            "Data transfer out: 15.77 MiB / 1 GiB",
            "TCP/TLS connections: 0 / 5,000");
    textTransport.responses.add(
        new NgrokMcpTransport.Response(
            200,
            "application/json",
            Json.stringify(
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    2L,
                    "result",
                    Map.of(
                        "content",
                        List.of(Map.of("type", "text", "text", report)),
                        "isError",
                        false)))));
    textTransport.responses.add(
        new NgrokMcpTransport.Response(
            200,
            "application/json",
            Json.stringify(
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    3L,
                    "result",
                    Map.of(
                        "structuredContent",
                        Map.of(
                            "limits",
                            List.of(
                                Map.of("name", "HTTP requests", "limit", 20_000L, "usage", 283L),
                                Map.of(
                                    "name",
                                    "Data transfer out",
                                    "limit",
                                    1_073_741_824L,
                                    "usage",
                                    16_537_067L),
                                Map.of(
                                    "name", "TCP connections", "limit", 5_000L, "usage", 0L))))))));

    NgrokAccountUsage usage = new NgrokMcpClient(textTransport, CLOCK).fetch(FAKE_TOKEN);

    assertEquals(283L, usage.httpRequests());
    assertEquals(20_000L, usage.httpRequestLimit());
    assertEquals(16_536_044L, usage.bytesOut());
    assertEquals(1_073_741_824L, usage.byteLimit());
    assertEquals(0L, usage.tcpConnections());
    assertEquals(5_000L, usage.tcpConnectionLimit());
  }

  private static void sseParserHandlesCommentsArraysAndLoneCarriageReturns() throws Exception {
    FakeTransport transport = new FakeTransport();
    transport.responses.add(initializeResponse());
    transport.responses.add(new NgrokMcpTransport.Response(202, "text/plain", ""));
    String report =
        String.join(
            "\n",
            "period: 2026-12-01T00:00:00Z to 2026-12-18T19:42:00Z",
            "plan: Free",
            "meters:",
            "  - name: http_requests",
            "    used: 12",
            "    included: 20000",
            "  - name: data_transfer_out_bytes",
            "    used: 34",
            "    included: 1073741824");
    Map<String, Object> usageMessage =
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            2L,
            "result",
            Map.of(
                "content",
                List.of(Map.of("type", "text", "text", report)),
                "isError",
                false));
    String body =
        ": keepalive\r\r"
            + "event: message\r"
            + "data: "
            + Json.stringify(List.of(usageMessage))
            + "\r\r";
    transport.responses.add(
        new NgrokMcpTransport.Response(200, "text/event-stream", body));
    transport.responses.add(
        sseMessage(
            3L,
            Map.of(
                "structuredContent",
                Map.of(
                    "limits",
                    List.of(
                        Map.of("name", "http_requests", "limit", 20_000L),
                        Map.of("name", "data_transfer_out_bytes", "limit", 1_073_741_824L),
                        Map.of("name", "tcp_connections", "limit", 5_000L, "usage", 0L)))),
            "\n"));

    NgrokAccountUsage usage = new NgrokMcpClient(transport, CLOCK).fetch(FAKE_TOKEN);

    assertEquals(12L, usage.httpRequests());
    assertEquals(34L, usage.bytesOut());
    assertEquals(5_000L, usage.tcpConnectionLimit());
  }

  private static void rejectsHttpErrorsJsonRpcErrorsAndMalformedPayloads() {
    expectFailure(
        failureTransport(
            new NgrokMcpTransport.Response(401, "text/plain", "Unauthorized")), "HTTP status 401");
    expectFailure(
        failureTransport(
            new NgrokMcpTransport.Response(
                200,
                "application/json",
                Json.stringify(
                    Map.of(
                        "jsonrpc",
                        "2.0",
                        "id",
                        2L,
                        "error",
                        Map.of(
                            "code",
                            -32_000L,
                            "message",
                            "missing required argument start_time"))))),
        "missing required argument start_time");
    expectFailure(
        failureTransport(
            new NgrokMcpTransport.Response(
                200, "text/event-stream", "event: message\ndata: not-json\n\n")),
        "invalid ngrok MCP SSE data");
    Map<String, Object> errorResult =
        Map.of(
            "content",
            List.of(Map.of("type", "text", "text", "token lacks ngrok:usage:read")),
            "isError",
            true);
    Map<String, Object> errorEnvelope = Map.of("jsonrpc", "2.0", "id", 2L, "result", errorResult);
    expectFailure(
        failureTransport(
            new NgrokMcpTransport.Response(
                200, "application/json", Json.stringify(errorEnvelope))),
        "token lacks ngrok:usage:read");
    Map<String, Object> missingEnvelope =
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            3L,
            "result",
            Map.of("content", List.of(Map.of("type", "text", "text", "hello")), "isError", false));
    expectFailure(
        failureTransport(
            new NgrokMcpTransport.Response(
                200, "application/json", Json.stringify(missingEnvelope))),
        "missing JSON-RPC response");
    FakeTransport initializeFails = new FakeTransport();
    initializeFails.responses.add(
        new NgrokMcpTransport.Response(401, "text/plain", "Unauthorized"));
    expectFailure(initializeFails, "HTTP status 401");
    FakeTransport echoesToken = new FakeTransport();
    echoesToken.responses.add(initializeResponse());
    echoesToken.responses.add(new NgrokMcpTransport.Response(202, "text/plain", ""));
    echoesToken.responses.add(
        new NgrokMcpTransport.Response(
            200,
            "application/json",
            Json.stringify(
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    2L,
                    "error",
                    Map.of("code", -32_000L, "message", "bad token " + FAKE_TOKEN)))));
    try {
      new NgrokMcpClient(echoesToken, CLOCK).fetch(FAKE_TOKEN);
      throw new AssertionError("expected IOException");
    } catch (IOException error) {
      assertContains("bad token", String.valueOf(error.getMessage()));
      assertNotContains(String.valueOf(error.getMessage()), FAKE_TOKEN);
    }
  }

  private static void transportRequestToStringRedactsToken() {
    NgrokMcpTransport.Request request =
        new NgrokMcpTransport.Request(
            "https://mcp.ngrok.com/mcp", FAKE_TOKEN, "application/json, text/event-stream", "{}");
    assertNotContains(String.valueOf(request), FAKE_TOKEN);
    assertContains("[redacted]", String.valueOf(request));
    assertFailsForNullRequest();
  }

  private static void rejectsInvalidHeaderText() {
    try {
      new NgrokMcpTransport.Request(
          "https://mcp.ngrok.com/mcp",
          FAKE_TOKEN,
          "application/json",
          "{}",
          Map.of("Mcp-Method", "tools/call\r\nInjected: yes"));
      throw new AssertionError("expected IllegalArgumentException");
    } catch (IllegalArgumentException expected) {
      assertNotContains(String.valueOf(expected.getMessage()), FAKE_TOKEN);
    }
  }

  private static void assertFailsForNullRequest() {
    try {
      new NgrokMcpTransport.Request(null, FAKE_TOKEN, "application/json", "{}");
      throw new AssertionError("expected NullPointerException");
    } catch (NullPointerException expected) {
      // expected
    }
  }

  private static NgrokMcpTransport.Response initializeResponse() {
    Map<String, Object> result =
        Map.of(
            "protocolVersion",
            "2025-06-18",
            "capabilities",
            Map.of(),
            "serverInfo",
            Map.of("name", "ngrok-mcp", "version", "1"));
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Mcp-Session-Id", SESSION_ID);
    return new NgrokMcpTransport.Response(
        200,
        "application/json",
        Json.stringify(Map.of("jsonrpc", "2.0", "id", 1L, "result", result)),
        headers);
  }

  private static FakeTransport failureTransport(NgrokMcpTransport.Response failure) {
    FakeTransport transport = new FakeTransport();
    transport.responses.add(initializeResponse());
    transport.responses.add(new NgrokMcpTransport.Response(202, "text/plain", ""));
    transport.responses.add(failure);
    return transport;
  }

  private static void expectFailure(NgrokMcpTransport transport, String expectedDetail) {
    try {
      new NgrokMcpClient(transport, CLOCK).fetch(FAKE_TOKEN);
      throw new AssertionError("expected IOException");
    } catch (IOException error) {
      assertNotContains(String.valueOf(error.getMessage()), FAKE_TOKEN);
      if (expectedDetail != null) {
        assertContains(expectedDetail, String.valueOf(error.getMessage()));
      }
    }
  }

  private static NgrokMcpTransport.Response sseMessage(
      long id, Object result, String lineEnding) {
    return sse(
        Json.stringify(Map.of("jsonrpc", "2.0", "id", id, "result", result)), lineEnding);
  }

  private static NgrokMcpTransport.Response sse(String json, String lineEnding) {
    return new NgrokMcpTransport.Response(
        200, "text/event-stream", "event: message" + lineEnding + "data: " + json + lineEnding + lineEnding);
  }

  private static final class FakeTransport implements NgrokMcpTransport {
    final List<Request> requests = new ArrayList<>();
    final List<Response> responses = new ArrayList<>();

    @Override
    public Response post(Request request) throws IOException {
      requests.add(request);
      if (responses.isEmpty()) {
        throw new IOException("no fake response queued");
      }
      return responses.remove(0);
    }
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
