package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** JVM tests for the ngrok MCP JSON-RPC/SSE client using fake transport responses. */
public final class NgrokMcpClientTest {
  private static final String FAKE_TOKEN = "ngrok_pat_fake_for_tests_only";

  public static void main(String[] args) throws Exception {
    postsToolCallsWithRequiredHeadersAndParsesSseUsageAndLimits();
    parsesStructuredContentAndTextReport();
    rejectsHttpErrorsJsonRpcErrorsAndMalformedPayloads();
    transportRequestToStringRedactsToken();
    System.out.println("PASS NgrokMcpClientTest");
  }

  private static void postsToolCallsWithRequiredHeadersAndParsesSseUsageAndLimits()
      throws Exception {
    FakeTransport transport = new FakeTransport();
    Map<String, Object> usagePayload =
        Map.of(
            "window",
            Map.of("start", "2026-12-01T00:00:00Z", "end", "2027-01-01T00:00:00Z"),
            "http_requests",
            Map.of("used", 283L),
            "data_transfer_out",
            Map.of("used", 16_537_067L),
            "tcp_connections",
            Map.of("used", 0L));
    transport.responses.add(
        sse(
            Json.stringify(
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    1L,
                    "result",
                    Map.of(
                        "content",
                        List.of(
                            Map.of("type", "text", "text", Json.stringify(usagePayload))),
                        "isError",
                        false)))));
    Map<String, Object> limitsPayload =
        Map.of(
            "limits",
            List.of(
                Map.of("name", "http_requests", "limit", 20_000L, "current_usage", 283L),
                Map.of(
                    "name",
                    "data_transfer_out",
                    "limit",
                    1_073_741_824L,
                    "current_usage",
                    16_537_067L),
                Map.of("name", "tcp_connections", "limit", 5_000L, "current_usage", 0L)));
    transport.responses.add(
        sse(
            Json.stringify(
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    2L,
                    "result",
                    Map.of("structuredContent", limitsPayload)))));

    NgrokAccountUsage usage = new NgrokMcpClient(transport).fetch(FAKE_TOKEN);

    assertEquals(
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L), usage);
    assertEquals(2, transport.requests.size());
    assertToolRequest(transport.requests.get(0), "platform_get_usage", "1");
    assertToolRequest(transport.requests.get(1), "platform_get_limits", "2");
  }

  private static void assertToolRequest(
      NgrokMcpTransport.Request request, String tool, String id) {
    assertEquals("https://mcp.ngrok.com/mcp", request.url());
    assertEquals(FAKE_TOKEN, request.token());
    assertEquals("application/json, text/event-stream", request.accept());
    Map<?, ?> body = (Map<?, ?>) Json.parse(request.body());
    assertEquals("2.0", body.get("jsonrpc"));
    assertEquals(Long.parseLong(id), body.get("id"));
    assertEquals("tools/call", body.get("method"));
    Map<?, ?> params = (Map<?, ?>) body.get("params");
    assertEquals(tool, params.get("name"));
    assertEquals(Map.of(), params.get("arguments"));
  }

  private static void parsesStructuredContentAndTextReport() throws Exception {
    FakeTransport textTransport = new FakeTransport();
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
                    1L,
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
                    2L,
                    "result",
                    Map.of(
                        "structuredContent",
                        Map.of(
                            "limits",
                            List.of(
                                Map.of(
                                    "name",
                                    "HTTP requests",
                                    "limit",
                                    20_000L,
                                    "usage",
                                    283L),
                                Map.of(
                                    "name",
                                    "Data transfer out",
                                    "limit",
                                    1_073_741_824L,
                                    "usage",
                                    16_537_067L),
                                Map.of(
                                    "name",
                                    "TCP connections",
                                    "limit",
                                    5_000L,
                                    "usage",
                                    0L))))))));

    NgrokAccountUsage usage = new NgrokMcpClient(textTransport).fetch(FAKE_TOKEN);

    assertEquals(283L, usage.httpRequests());
    assertEquals(20_000L, usage.httpRequestLimit());
    assertEquals(16_536_044L, usage.bytesOut());
    assertEquals(1_073_741_824L, usage.byteLimit());
    assertEquals(0L, usage.tcpConnections());
    assertEquals(5_000L, usage.tcpConnectionLimit());
  }

  private static void rejectsHttpErrorsJsonRpcErrorsAndMalformedPayloads() {
    expectFailure(
        transportWith(new NgrokMcpTransport.Response(401, "text/plain", "Unauthorized")));
    expectFailure(
        transportWith(
            new NgrokMcpTransport.Response(
                200,
                "application/json",
                Json.stringify(
                    Map.of(
                        "jsonrpc",
                        "2.0",
                        "id",
                        1L,
                        "error",
                        Map.of("code", -32_000L, "message", "Unauthorized"))))));
    expectFailure(
        transportWith(
            new NgrokMcpTransport.Response(
                200, "text/event-stream", "event: message\ndata: not-json\n\n")));
    Map<String, Object> errorResult =
        Map.of(
            "content",
            List.of(Map.of("type", "text", "text", "HTTP requests: 283 / 20,000")),
            "isError",
            true);
    Map<String, Object> errorEnvelope =
        Map.of("jsonrpc", "2.0", "id", 1L, "result", errorResult);
    expectFailure(
        transportWith(
            new NgrokMcpTransport.Response(200, "application/json", Json.stringify(errorEnvelope))));
    Map<String, Object> missingEnvelope =
        Map.of(
            "jsonrpc",
            "2.0",
            "id",
            2L,
            "result",
            Map.of(
                "content",
                List.of(Map.of("type", "text", "text", "hello")),
                "isError",
                false));
    expectFailure(
        transportWith(
            new NgrokMcpTransport.Response(
                200, "application/json", Json.stringify(missingEnvelope))));
  }

  private static void transportRequestToStringRedactsToken() {
    NgrokMcpTransport.Request request =
        new NgrokMcpTransport.Request(
            "https://mcp.ngrok.com/mcp", FAKE_TOKEN, "application/json, text/event-stream", "{}");
    assertNotContains(String.valueOf(request), FAKE_TOKEN);
    assertContains("[redacted]", String.valueOf(request));
    assertFailsForNullRequest();
  }

  private static void assertFailsForNullRequest() {
    try {
      new NgrokMcpTransport.Request(null, FAKE_TOKEN, "application/json", "{}");
      throw new AssertionError("expected NullPointerException");
    } catch (NullPointerException expected) {
      // expected
    }
  }

  private static FakeTransport transportWith(NgrokMcpTransport.Response response) {
    FakeTransport transport = new FakeTransport();
    transport.responses.add(response);
    return transport;
  }

  private static void expectFailure(NgrokMcpTransport transport) {
    try {
      new NgrokMcpClient(transport).fetch(FAKE_TOKEN);
      throw new AssertionError("expected IOException");
    } catch (IOException error) {
      assertNotContains(String.valueOf(error.getMessage()), FAKE_TOKEN);
    }
  }

  private static NgrokMcpTransport.Response sse(String json) {
    return new NgrokMcpTransport.Response(
        200, "text/event-stream", "event: message\ndata: " + json + "\n\n");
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
