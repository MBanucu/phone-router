package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM integration test: real HTTPS POST transport against a loopback fake ngrok MCP server. */
public final class NgrokMcpServerTest {
  private static final String FAKE_TOKEN = "ngrok_pat_fake_for_tests_only";
  private static final String SESSION_ID = "fake-session-id";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-18T19:42:00Z"), ZoneOffset.UTC);

  public static void main(String[] args) throws Exception {
    fetchesQuotaThroughFakeServerWithSessionHeadersAndBillingCycleArgs();
    surfacesHttpAndJsonRpcErrorsWithoutLeakingToken();
    System.out.println("PASS NgrokMcpServerTest");
  }

  private static void fetchesQuotaThroughFakeServerWithSessionHeadersAndBillingCycleArgs()
      throws Exception {
    List<RecordedRequest> seen = new ArrayList<>();
    HttpServer.Handler handler =
        request -> {
          seen.add(new RecordedRequest(request.headers(), request.bodyText()));
          Map<String, Object> body = (Map<String, Object>) Json.parse(request.bodyText());
          String method = (String) body.get("method");
          if ("initialize".equals(method)) {
            return json(
                200,
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    body.get("id"),
                    "result",
                    Map.of(
                        "protocolVersion",
                        "2025-06-18",
                        "capabilities",
                        Map.of(),
                        "serverInfo",
                        Map.of("name", "fake-ngrok", "version", "1"))),
                Map.of("Mcp-Session-Id", SESSION_ID));
          }
          if ("notifications/initialized".equals(method)) {
            return new Response(202, Map.of("Content-Type", "text/plain"), new byte[0]);
          }
          Map<?, ?> params = (Map<?, ?>) body.get("params");
          String tool = (String) params.get("name");
          if ("platform_get_usage".equals(tool)) {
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
            String payload =
                Json.stringify(
                    Map.of(
                        "jsonrpc",
                        "2.0",
                        "id",
                        body.get("id"),
                        "result",
                        Map.of(
                            "content",
                            List.of(Map.of("type", "text", "text", report)),
                            "isError",
                            false)));
            String sse = "event: message\r\ndata: " + payload + "\r\n\r\n";
            return new Response(
                200,
                Map.of("Content-Type", "text/event-stream"),
                sse.getBytes(StandardCharsets.UTF_8));
          }
          if ("platform_get_limits".equals(tool)) {
            Map<String, Object> limits =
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
                        Map.of("name", "tcp_connections", "limit", 5_000L, "usage", 0L)));
            return json(
                200,
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    body.get("id"),
                    "result",
                    Map.of("structuredContent", limits)),
                Map.of());
          }
          return Response.text(404, "unknown tool");
        };
    try (HttpServer server =
        new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      server.start();
      String endpoint = "http://127.0.0.1:" + server.port() + "/mcp";
      NgrokAccountUsage usage =
          new NgrokMcpClient(new HttpsNgrokMcpTransport(), endpoint, CLOCK)
              .fetch("  " + FAKE_TOKEN + "\n");

      assertEquals(
          new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L), usage);
      assertEquals(4, seen.size());
      for (RecordedRequest request : seen) {
        assertEquals("Bearer " + FAKE_TOKEN, request.header("Authorization"));
        assertEquals("application/json, text/event-stream", request.header("Accept"));
        assertEquals("application/json", request.header("Content-Type"));
      }
      Map<String, Object> initialize = (Map<String, Object>) Json.parse(seen.get(0).body());
      assertEquals("initialize", initialize.get("method"));
      Map<String, Object> initialized = (Map<String, Object>) Json.parse(seen.get(1).body());
      assertEquals("notifications/initialized", initialized.get("method"));
      assertEquals(SESSION_ID, seen.get(1).header("Mcp-Session-Id"));
      assertEquals("2025-06-18", seen.get(1).header("MCP-Protocol-Version"));
      Map<String, Object> usageCall = (Map<String, Object>) Json.parse(seen.get(2).body());
      assertEquals("tools/call", usageCall.get("method"));
      Map<String, Object> usageParams = (Map<String, Object>) usageCall.get("params");
      assertEquals("platform_get_usage", usageParams.get("name"));
      assertEquals(
          Map.of(
              "start_time",
              "2026-12-01T00:00:00Z",
              "end_time",
              "2026-12-18T19:42:00Z",
              "context",
              "Show my current monthly ngrok account usage and plan limits."),
          usageParams.get("arguments"));
      assertEquals("platform_get_usage", seen.get(2).header("Mcp-Name"));
      assertEquals(SESSION_ID, seen.get(2).header("Mcp-Session-Id"));
      assertEquals("2025-06-18", seen.get(2).header("MCP-Protocol-Version"));
      Map<String, Object> limitsCall = (Map<String, Object>) Json.parse(seen.get(3).body());
      Map<String, Object> limitsParams = (Map<String, Object>) limitsCall.get("params");
      assertEquals("platform_get_limits", limitsParams.get("name"));
      assertEquals(Map.of(), limitsParams.get("arguments"));
    }
  }

  private static void surfacesHttpAndJsonRpcErrorsWithoutLeakingToken() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    HttpServer.Handler handler =
        request -> {
          if (calls.getAndIncrement() == 0) {
            return Response.text(401, "Unauthorized");
          }
          Map<String, Object> body = (Map<String, Object>) Json.parse(request.bodyText());
          return json(
              200,
              Map.of(
                  "jsonrpc",
                  "2.0",
                  "id",
                  body.get("id"),
                  "result",
                  Map.of(
                      "protocolVersion",
                      "2025-06-18",
                      "capabilities",
                      Map.of(),
                      "serverInfo",
                      Map.of("name", "fake-ngrok", "version", "1"))),
              Map.of());
        };
    try (HttpServer unauthorized =
            new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      unauthorized.start();
      String endpoint = "http://127.0.0.1:" + unauthorized.port() + "/mcp";
      try {
        new NgrokMcpClient(new HttpsNgrokMcpTransport(), endpoint, CLOCK).fetch(FAKE_TOKEN);
        throw new AssertionError("expected IOException");
      } catch (IOException error) {
        assertContains("HTTP status 401", String.valueOf(error.getMessage()));
        assertNotContains(String.valueOf(error.getMessage()), FAKE_TOKEN);
      }
    }
    HttpServer.Handler errorHandler =
        request -> {
          Map<String, Object> body = (Map<String, Object>) Json.parse(request.bodyText());
          if ("initialize".equals(body.get("method"))) {
            return json(
                200,
                Map.of(
                    "jsonrpc",
                    "2.0",
                    "id",
                    body.get("id"),
                    "result",
                    Map.of(
                        "protocolVersion",
                        "2025-06-18",
                        "capabilities",
                        Map.of(),
                        "serverInfo",
                        Map.of("name", "fake-ngrok", "version", "1"))),
                Map.of());
          }
          if ("notifications/initialized".equals(body.get("method"))) {
            return new Response(202, Map.of("Content-Type", "text/plain"), new byte[0]);
          }
          return json(
              200,
              Map.of(
                  "jsonrpc",
                  "2.0",
                  "id",
                  body.get("id"),
                  "error",
                  Map.of("code", -32_000L, "message", "bad credential " + FAKE_TOKEN)),
              Map.of());
        };
    try (HttpServer rpcError = new HttpServer(InetAddress.getLoopbackAddress(), 0, errorHandler)) {
      rpcError.start();
      String endpoint = "http://127.0.0.1:" + rpcError.port() + "/mcp";
      try {
        new NgrokMcpClient(new HttpsNgrokMcpTransport(), endpoint, CLOCK).fetch(FAKE_TOKEN);
        throw new AssertionError("expected IOException");
      } catch (IOException error) {
        assertContains("bad credential", String.valueOf(error.getMessage()));
        assertNotContains(String.valueOf(error.getMessage()), FAKE_TOKEN);
      }
    }
  }

  private static Response json(int status, Map<String, Object> body, Map<String, String> headers) {
    Map<String, String> responseHeaders = new LinkedHashMap<>(headers);
    responseHeaders.put("Content-Type", "application/json");
    return new Response(
        status, responseHeaders, Json.stringify(body).getBytes(StandardCharsets.UTF_8));
  }

  private record RecordedRequest(Map<String, String> headers, String body) {
    String header(String name) {
      for (Map.Entry<String, String> entry : headers.entrySet()) {
        if (entry.getKey().equalsIgnoreCase(name)) {
          return entry.getValue();
        }
      }
      return null;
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
