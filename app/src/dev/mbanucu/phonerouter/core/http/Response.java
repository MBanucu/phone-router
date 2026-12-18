package dev.mbanucu.phonerouter.core.http;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** An HTTP response. The server supplies Content-Length and Connection headers. */
public final class Response {
  private final int status;
  private final Map<String, String> headers;
  private final byte[] body;
  private final Optional<WebSocketHandler> webSocketHandler;

  public Response(int status, Map<String, String> headers, byte[] body) {
    this(status, headers, body, Optional.empty());
  }

  private Response(
      int status,
      Map<String, String> headers,
      byte[] body,
      Optional<WebSocketHandler> webSocketHandler) {
    if (status < 100 || status > 599) {
      throw new IllegalArgumentException("invalid HTTP status: " + status);
    }
    if (status == 101 && webSocketHandler.isEmpty()) {
      throw new IllegalArgumentException("101 response requires a WebSocketHandler");
    }
    this.status = status;
    Map<String, String> copy = new LinkedHashMap<>();
    copy.putAll(Objects.requireNonNull(headers, "headers"));
    this.headers = Collections.unmodifiableMap(copy);
    this.body = Objects.requireNonNull(body, "body").clone();
    this.webSocketHandler = webSocketHandler;
  }

  public int status() {
    return status;
  }

  public Map<String, String> headers() {
    return headers;
  }

  public byte[] body() {
    return body.clone();
  }

  /** Handler to run on the connection after a 101 Switching Protocols response. */
  public Optional<WebSocketHandler> webSocketHandler() {
    return webSocketHandler;
  }

  public static Response switchingProtocols(Map<String, String> headers, WebSocketHandler handler) {
    return new Response(
        101, headers, new byte[0], Optional.of(Objects.requireNonNull(handler, "handler")));
  }

  public static Response methodNotAllowed(String allow) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Allow", allow);
    return new Response(405, headers, "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
  }

  public static Response text(int status, String text) {
    return text(status, "text/plain; charset=utf-8", text);
  }

  public static Response text(int status, String contentType, String text) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", contentType);
    return new Response(
        status, headers, Objects.requireNonNull(text, "text").getBytes(StandardCharsets.UTF_8));
  }
}
