package dev.mbanucu.phonerouter.core.http;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Validates RFC 6455 upgrade requests and builds the 101 response. */
public final class WebSocketHandshake {
  private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
  private static final String VERSION = "13";
  private static final String WEBSOCKET = "websocket";

  private WebSocketHandshake() {}

  public static Response accept(Request request, WebSocketHandler handler) {
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(handler, "handler");
    if (!requestsUpgrade(request) || !VERSION.equals(request.header("Sec-WebSocket-Version"))) {
      return upgradeRequired();
    }
    String key = request.header("Sec-WebSocket-Key");
    if (key == null || key.isBlank()) {
      return Response.text(400, "Bad Request");
    }
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Upgrade", WEBSOCKET);
    headers.put("Connection", "Upgrade");
    headers.put("Sec-WebSocket-Accept", acceptKey(key));
    return Response.switchingProtocols(headers, handler);
  }

  public static String acceptKey(String key) {
    if (key == null || key.isBlank()) {
      throw new IllegalArgumentException("WebSocket key must not be blank");
    }
    try {
      MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
      byte[] digest = sha1.digest((key.trim() + GUID).getBytes(StandardCharsets.ISO_8859_1));
      return Base64.getEncoder().encodeToString(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-1 is required for the WebSocket handshake", e);
    }
  }

  private static boolean requestsUpgrade(Request request) {
    return hasToken(request.header("Upgrade"), WEBSOCKET)
        && hasToken(request.header("Connection"), "upgrade");
  }

  private static boolean hasToken(String header, String token) {
    if (header == null) {
      return false;
    }
    for (String part : header.split(",")) {
      if (part.trim().equalsIgnoreCase(token)) {
        return true;
      }
    }
    return false;
  }

  private static Response upgradeRequired() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Connection", "Upgrade");
    headers.put("Upgrade", WEBSOCKET);
    headers.put("Sec-WebSocket-Version", VERSION);
    return new Response(426, headers, "Upgrade Required".getBytes(StandardCharsets.UTF_8));
  }
}
