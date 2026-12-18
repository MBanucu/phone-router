package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Minimal ngrok MCP JSON-RPC client: calls platform_get_usage and platform_get_limits over
 * Streamable HTTP, accepts JSON or SSE responses, and never logs the bearer token.
 */
public final class NgrokMcpClient {
  static final String ENDPOINT_URL = "https://mcp.ngrok.com/mcp";
  static final String ACCEPT_HEADER = "application/json, text/event-stream";
  private static final String USAGE_TOOL = "platform_get_usage";
  private static final String LIMITS_TOOL = "platform_get_limits";

  private final NgrokMcpTransport transport;

  public NgrokMcpClient(NgrokMcpTransport transport) {
    this.transport = Objects.requireNonNull(transport, "transport");
  }

  public NgrokAccountUsage fetch(String rawToken) throws IOException {
    String token;
    try {
      token = NgrokToken.normalize(rawToken);
    } catch (IllegalArgumentException invalid) {
      throw new IOException("invalid ngrok token");
    }
    Object usageResult = callTool(token, USAGE_TOOL, 1L);
    Object limitsResult = callTool(token, LIMITS_TOOL, 2L);
    try {
      return NgrokUsageParser.parse(usageResult, limitsResult);
    } catch (RuntimeException invalid) {
      throw new IOException("invalid ngrok MCP quota response", invalid);
    }
  }

  private Object callTool(String token, String tool, long id) throws IOException {
    String body =
        Json.stringify(
            Map.of(
                "jsonrpc",
                "2.0",
                "id",
                id,
                "method",
                "tools/call",
                "params",
                Map.of("name", tool, "arguments", Map.of())));
    NgrokMcpTransport.Response response =
        transport.post(new NgrokMcpTransport.Request(ENDPOINT_URL, token, ACCEPT_HEADER, body));
    if (response.status() < 200 || response.status() >= 300) {
      throw new IOException("ngrok MCP HTTP status " + response.status());
    }
    return parseRpcResult(response.body(), id);
  }

  private static Object parseRpcResult(String body, long expectedId) throws IOException {
    List<Object> messages = parseMessages(body);
    for (Object message : messages) {
      if (!(message instanceof Map<?, ?> map)) {
        continue;
      }
      if (!idMatches(map, expectedId)) {
        continue;
      }
      if (map.get("error") != null) {
        throw new IOException("ngrok MCP JSON-RPC error");
      }
      if (!map.containsKey("result")) {
        continue;
      }
      Object result = map.get("result");
      if (!(result instanceof Map<?, ?> resultMap)) {
        throw new IOException("ngrok MCP result must be an object");
      }
      if (Boolean.TRUE.equals(resultMap.get("isError"))) {
        throw new IOException("ngrok MCP tool error");
      }
      return resultMap;
    }
    throw new IOException("ngrok MCP missing JSON-RPC response");
  }

  private static List<Object> parseMessages(String body) throws IOException {
    String stripped = body == null ? "" : body.strip();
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
      if (parsed instanceof List<?> list) {
        return new ArrayList<>(list);
      }
      return List.of(parsed);
    }
    return parseSseMessages(body);
  }

  private static List<Object> parseSseMessages(String body) throws IOException {
    List<Object> messages = new ArrayList<>();
    StringBuilder data = new StringBuilder();
    boolean hasData = false;
    for (String line : body.split("\\r?\\n", -1)) {
      if (line.isEmpty()) {
        if (hasData) {
          addSseMessage(data.toString(), messages);
          data.setLength(0);
          hasData = false;
        }
        continue;
      }
      if (line.startsWith(":")) {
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
      messages.add(Json.parse(data));
    } catch (RuntimeException invalid) {
      throw new IOException("invalid ngrok MCP SSE data", invalid);
    }
  }

  private static boolean idMatches(Map<?, ?> message, long expectedId) {
    if (!message.containsKey("id")) {
      return true;
    }
    Object id = message.get("id");
    return id instanceof Number number && number.longValue() == expectedId;
  }
}
