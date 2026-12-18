package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.Response;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Opaque 401 response for missing or invalid bearer credentials. */
public final class UnauthorizedResponse {
  private UnauthorizedResponse() {}

  public static Response create() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("WWW-Authenticate", "Bearer");
    return new Response(401, headers, "Unauthorized".getBytes(StandardCharsets.UTF_8));
  }
}
