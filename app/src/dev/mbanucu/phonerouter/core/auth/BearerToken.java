package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.Request;
import java.util.Optional;

/** Extracts the token from an Authorization: Bearer request header. */
public final class BearerToken {
  private static final String SCHEME = "Bearer";

  private BearerToken() {}

  public static Optional<String> from(Request request) {
    String header = request.header("Authorization");
    if (header == null) {
      return Optional.empty();
    }
    String[] parts = header.trim().split("\\s+", 2);
    if (parts.length != 2 || !SCHEME.equalsIgnoreCase(parts[0])) {
      return Optional.empty();
    }
    String token = parts[1].trim();
    return token.isEmpty() ? Optional.empty() : Optional.of(token);
  }
}
