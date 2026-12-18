package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.http.Response;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Shared response builders for the admin API handlers. */
final class AdminResponses {
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  private AdminResponses() {}

  static Response json(int status, String body) {
    return Response.text(status, JSON_TYPE, body);
  }

  static Response methodNotAllowed(String allow) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Allow", allow);
    return new Response(405, headers, "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
  }
}
