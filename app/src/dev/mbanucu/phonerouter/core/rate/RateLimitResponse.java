package dev.mbanucu.phonerouter.core.rate;

import dev.mbanucu.phonerouter.core.http.Response;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** HTTP 429 response carrying the Retry-After header for exceeded rate limits. */
public final class RateLimitResponse {
  private RateLimitResponse() {}

  public static Response tooManyRequests(long retryAfterSeconds) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Retry-After", Long.toString(retryAfterSeconds));
    return new Response(429, headers, "Too Many Requests".getBytes(StandardCharsets.UTF_8));
  }
}
