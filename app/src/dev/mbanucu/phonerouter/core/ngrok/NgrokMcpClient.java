package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Minimal ngrok MCP JSON-RPC client: initializes a Streamable HTTP session, calls
 * platform_get_usage for the current UTC billing cycle and platform_get_limits over JSON/SSE, and
 * never logs the bearer token.
 */
public final class NgrokMcpClient {
  static final String ENDPOINT_URL = "https://mcp.ngrok.com/mcp";
  static final String ACCEPT_HEADER = "application/json, text/event-stream";
  static final String PROTOCOL_VERSION = "2025-06-18";
  private static final String USAGE_TOOL = "platform_get_usage";
  private static final String LIMITS_TOOL = "platform_get_limits";
  private static final String CLIENT_NAME = "phone-router";
  private static final String CLIENT_VERSION = "1";
  private static final String USAGE_CONTEXT =
      "Show my current monthly ngrok account usage and plan limits.";
  private static final int MAX_HEADER_VALUE_LENGTH = 512;

  private final NgrokMcpTransport transport;
  private final String endpointUrl;
  private final Clock clock;

  public NgrokMcpClient(NgrokMcpTransport transport) {
    this(transport, ENDPOINT_URL, Clock.systemUTC());
  }

  public NgrokMcpClient(NgrokMcpTransport transport, Clock clock) {
    this(transport, ENDPOINT_URL, clock);
  }

  public NgrokMcpClient(NgrokMcpTransport transport, String endpointUrl, Clock clock) {
    this.transport = Objects.requireNonNull(transport, "transport");
    this.endpointUrl = requireEndpoint(endpointUrl);
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  public NgrokAccountUsage fetch(String rawToken) throws IOException {
    String token;
    try {
      token = NgrokToken.normalize(rawToken);
    } catch (IllegalArgumentException invalid) {
      throw new IOException("invalid ngrok token");
    }
    Session session = initialize(token);
    notifyInitialized(token, session);
    Object usageResult = callTool(token, session, USAGE_TOOL, billingCycleArguments(), 2L);
    Object limitsResult = callTool(token, session, LIMITS_TOOL, Map.of(), 3L);
    try {
      return NgrokUsageParser.parse(usageResult, limitsResult);
    } catch (RuntimeException invalid) {
      throw new IOException("invalid ngrok MCP quota response", invalid);
    }
  }

  private Session initialize(String token) throws IOException {
    Map<String, Object> params =
        Map.of(
            "protocolVersion",
            PROTOCOL_VERSION,
            "capabilities",
            Map.of(),
            "clientInfo",
            Map.of("name", CLIENT_NAME, "version", CLIENT_VERSION));
    String body = Json.stringify(rpcBody("initialize", 1L, params));
    NgrokMcpTransport.Response response = transport.post(request(token, body, Map.of()));
    requireSuccess(response);
    Object result = parseRpcResult(response.body(), 1L, token);
    String protocolVersion = PROTOCOL_VERSION;
    if (result instanceof Map<?, ?> map
        && map.get("protocolVersion") instanceof String negotiated
        && !negotiated.isBlank()) {
      protocolVersion = requireHeaderValue("protocol version", negotiated);
    }
    String sessionId = "";
    Optional<String> rawSessionId =
        response.header("Mcp-Session-Id").filter(value -> !value.isBlank());
    if (rawSessionId.isPresent()) {
      sessionId = requireHeaderValue("session id", rawSessionId.get());
    }
    return new Session(protocolVersion, sessionId);
  }

  private void notifyInitialized(String token, Session session) throws IOException {
    String body = Json.stringify(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
    NgrokMcpTransport.Response response =
        transport.post(
            request(
                token, body, headersFor(session, "notifications/initialized", Optional.empty())));
    requireSuccess(response);
  }

  private Object callTool(
      String token, Session session, String tool, Map<String, Object> arguments, long id)
      throws IOException {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("name", tool);
    params.put("arguments", arguments);
    if (session.protocolVersion().startsWith("2026-")) {
      params.put(
          "_meta",
          Map.of(
              "io.modelcontextprotocol/protocolVersion",
              session.protocolVersion(),
              "io.modelcontextprotocol/clientCapabilities",
              Map.of()));
    }
    String body = Json.stringify(rpcBody("tools/call", id, params));
    NgrokMcpTransport.Response response =
        transport.post(request(token, body, headersFor(session, "tools/call", Optional.of(tool))));
    requireSuccess(response);
    return parseRpcResult(response.body(), id, token);
  }

  private Map<String, Object> billingCycleArguments() {
    Instant now = clock.instant();
    YearMonth month = YearMonth.from(now.atZone(ZoneOffset.UTC));
    Instant start = month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    Instant end = now.truncatedTo(ChronoUnit.SECONDS);
    return Map.of(
        "start_time",
        DateTimeFormatter.ISO_INSTANT.format(start),
        "end_time",
        DateTimeFormatter.ISO_INSTANT.format(end),
        "context",
        USAGE_CONTEXT);
  }

  private NgrokMcpTransport.Request request(
      String token, String body, Map<String, String> headers) {
    return new NgrokMcpTransport.Request(endpointUrl, token, ACCEPT_HEADER, body, headers);
  }

  private static Map<String, String> headersFor(
      Session session, String method, Optional<String> toolName) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("MCP-Protocol-Version", session.protocolVersion());
    if (!session.sessionId().isEmpty()) {
      headers.put("Mcp-Session-Id", session.sessionId());
    }
    headers.put("Mcp-Method", method);
    toolName.ifPresent(name -> headers.put("Mcp-Name", name));
    return headers;
  }

  private static Map<String, Object> rpcBody(String method, long id, Map<String, Object> params) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("jsonrpc", "2.0");
    body.put("id", id);
    body.put("method", method);
    body.put("params", params);
    return body;
  }

  private static void requireSuccess(NgrokMcpTransport.Response response) throws IOException {
    if (response.status() == 401) {
      throw new NgrokMcpAuthException("ngrok MCP HTTP status 401");
    }
    if (response.status() < 200 || response.status() >= 300) {
      throw new IOException("ngrok MCP HTTP status " + response.status());
    }
  }

  private static Object parseRpcResult(String body, long expectedId, String token)
      throws IOException {
    List<Object> messages = parseMessages(body);
    for (Object message : messages) {
      if (!(message instanceof Map<?, ?> map)) {
        continue;
      }
      if (!idMatches(map, expectedId)) {
        continue;
      }
      if (map.get("error") != null) {
        String detail = errorDetail(map.get("error"), token);
        throw new IOException(
            detail.isEmpty() ? "ngrok MCP JSON-RPC error" : "ngrok MCP JSON-RPC error: " + detail);
      }
      if (!map.containsKey("result")) {
        continue;
      }
      Object result = map.get("result");
      if (!(result instanceof Map<?, ?> resultMap)) {
        throw new IOException("ngrok MCP result must be an object");
      }
      if (Boolean.TRUE.equals(resultMap.get("isError"))) {
        String detail = toolErrorDetail(resultMap, token);
        throw new IOException(
            detail.isEmpty() ? "ngrok MCP tool error" : "ngrok MCP tool error: " + detail);
      }
      return resultMap;
    }
    throw new IOException("ngrok MCP missing JSON-RPC response");
  }

  private static String errorDetail(Object error, String token) {
    if (error instanceof Map<?, ?> map && map.get("message") instanceof String message) {
      return NgrokFailure.detail(message, token);
    }
    if (error instanceof String message) {
      return NgrokFailure.detail(message, token);
    }
    return "";
  }

  private static String toolErrorDetail(Map<?, ?> resultMap, String token) {
    if (resultMap.get("content") instanceof List<?> items) {
      for (Object item : items) {
        if (item instanceof Map<?, ?> map && map.get("text") instanceof String text) {
          String sanitized = NgrokFailure.detail(text, token);
          if (!sanitized.isEmpty()) {
            return sanitized;
          }
        }
      }
    }
    return "";
  }

  private static List<Object> parseMessages(String body) throws IOException {
    String withoutBom = stripBom(body == null ? "" : body);
    String stripped = withoutBom.strip();
    if (stripped.isEmpty()) {
      throw new IOException("ngrok MCP empty response");
    }
    if (stripped.startsWith("{") || stripped.startsWith("[")) {
      Object parsed;
      try {
        parsed = Json.parse(stripped);
      } catch (RuntimeException invalid) {
        throw new IOException("invalid ngrok MCP JSON response", invalid);
      }
      List<Object> messages = new ArrayList<>();
      addParsed(parsed, messages);
      return messages;
    }
    return parseSseMessages(withoutBom);
  }

  private static List<Object> parseSseMessages(String body) throws IOException {
    List<Object> messages = new ArrayList<>();
    StringBuilder data = new StringBuilder();
    boolean hasData = false;
    for (String line : body.split("\\r\\n|\\r|\\n", -1)) {
      if (line.isEmpty()) {
        if (hasData) {
          addSseMessage(data.toString(), messages);
          data.setLength(0);
          hasData = false;
        }
        continue;
      }
      if (line.startsWith(":")
          || line.startsWith("event:")
          || line.startsWith("id:")
          || line.startsWith("retry:")) {
        continue;
      }
      if (line.startsWith("data:")) {
        String value = line.substring(5);
        if (value.startsWith(" ")) {
          value = value.substring(1);
        }
        if (hasData) {
          data.append('\n');
        }
        data.append(value);
        hasData = true;
      } else if (line.equals("data")) {
        if (hasData) {
          data.append('\n');
        }
        hasData = true;
      }
    }
    if (hasData) {
      addSseMessage(data.toString(), messages);
    }
    if (messages.isEmpty()) {
      throw new IOException("ngrok MCP SSE response had no data events");
    }
    return messages;
  }

  private static void addSseMessage(String data, List<Object> messages) throws IOException {
    if (data.isBlank()) {
      return;
    }
    try {
      addParsed(Json.parse(data), messages);
    } catch (RuntimeException invalid) {
      throw new IOException("invalid ngrok MCP SSE data", invalid);
    }
  }

  private static void addParsed(Object parsed, List<Object> messages) {
    if (parsed instanceof List<?> list) {
      for (Object item : list) {
        addParsed(item, messages);
      }
      return;
    }
    messages.add(parsed);
  }

  private static boolean idMatches(Map<?, ?> message, long expectedId) {
    if (!message.containsKey("id")) {
      return true;
    }
    Object id = message.get("id");
    return id instanceof Number number && number.longValue() == expectedId;
  }

  private static String requireEndpoint(String endpointUrl) {
    Objects.requireNonNull(endpointUrl, "endpointUrl");
    URI uri;
    try {
      uri = URI.create(endpointUrl);
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException("invalid ngrok MCP endpoint URL");
    }
    String scheme = uri.getScheme();
    if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
      throw new IllegalArgumentException("ngrok MCP endpoint URL must use http or https");
    }
    if (uri.getHost() == null || uri.getHost().isBlank()) {
      throw new IllegalArgumentException("ngrok MCP endpoint URL requires a host");
    }
    return endpointUrl;
  }

  private static String requireHeaderValue(String name, String value) throws IOException {
    String trimmed = value.strip();
    if (trimmed.isEmpty() || trimmed.length() > MAX_HEADER_VALUE_LENGTH) {
      throw new IOException("invalid ngrok MCP " + name);
    }
    for (int index = 0; index < trimmed.length(); index++) {
      char current = trimmed.charAt(index);
      if (current < 0x20 || current == 0x7f || current > 0x7e) {
        throw new IOException("invalid ngrok MCP " + name);
      }
    }
    return trimmed;
  }

  private static String stripBom(String value) {
    return value.startsWith("\uFEFF") ? value.substring(1) : value;
  }

  private record Session(String protocolVersion, String sessionId) {}
}
