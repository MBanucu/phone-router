package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Bearer-token middleware for protected directory paths. */
public final class TokenAuth implements HttpServer.Handler {
  private static final List<String> PROTECTED_PREFIXES =
      List.of("/_admin", "/_resolve", "/_agent", "/_events");
  private static final String BEARER_SCHEME = "Bearer";

  private final HttpServer.Handler delegate;
  private final TokenVerifier verifier;

  public TokenAuth(HttpServer.Handler delegate, TokenVerifier verifier) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.verifier = Objects.requireNonNull(verifier, "verifier");
  }

  @Override
  public Response handle(Request request) throws Exception {
    if (requiresAuth(request.path()) && !hasValidToken(request)) {
      return unauthorized();
    }
    return delegate.handle(request);
  }

  private boolean hasValidToken(Request request) {
    return bearerToken(request.header("Authorization")).map(verifier::verify).orElse(false);
  }

  private static Optional<String> bearerToken(String header) {
    if (header == null) {
      return Optional.empty();
    }
    String[] parts = header.trim().split("\\s+", 2);
    if (parts.length != 2 || !BEARER_SCHEME.equalsIgnoreCase(parts[0])) {
      return Optional.empty();
    }
    String token = parts[1].trim();
    return token.isEmpty() ? Optional.empty() : Optional.of(token);
  }

  private static boolean requiresAuth(String path) {
    for (String prefix : PROTECTED_PREFIXES) {
      if (path.equals(prefix) || path.startsWith(prefix + "/")) {
        return true;
      }
    }
    return false;
  }

  private static Response unauthorized() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("WWW-Authenticate", BEARER_SCHEME);
    return new Response(401, headers, "Unauthorized".getBytes(StandardCharsets.UTF_8));
  }
}
