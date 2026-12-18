package dev.mbanucu.phonerouter.core.ngrok;

import java.util.Objects;
import java.util.Optional;

/** App-private ngrok MCP OAuth credentials: short-lived access token plus refresh token. */
public record OAuthTokens(
    String accessToken,
    Optional<String> refreshToken,
    long expiresAtMillis,
    Optional<String> scope) {
  private static final int MAX_SCOPE_LENGTH = 1024;

  public OAuthTokens {
    accessToken = NgrokToken.normalize(Objects.requireNonNull(accessToken, "accessToken"));
    Objects.requireNonNull(refreshToken, "refreshToken");
    if (refreshToken.isPresent()) {
      refreshToken = Optional.of(NgrokToken.normalize(refreshToken.get()));
    }
    if (expiresAtMillis <= 0) {
      throw new IllegalArgumentException("expiresAtMillis must be positive");
    }
    scope = normalizeScope(scope);
  }

  public OAuthTokens(String accessToken, Optional<String> refreshToken, long expiresAtMillis) {
    this(accessToken, refreshToken, expiresAtMillis, Optional.empty());
  }

  public boolean hasRefreshToken() {
    return refreshToken.isPresent();
  }

  public boolean accessExpired(long nowMillis, long skewMillis) {
    return expiresAtMillis - skewMillis <= nowMillis;
  }

  private static Optional<String> normalizeScope(Optional<String> rawScope) {
    Objects.requireNonNull(rawScope, "scope");
    if (rawScope.isEmpty()) {
      return Optional.empty();
    }
    String normalized = rawScope.get().strip();
    if (normalized.isEmpty() || normalized.length() > MAX_SCOPE_LENGTH) {
      throw new IllegalArgumentException("OAuth scope must be non-blank and bounded");
    }
    for (int index = 0; index < normalized.length(); index++) {
      char current = normalized.charAt(index);
      if (current < 0x20 || current == 0x7f) {
        throw new IllegalArgumentException("OAuth scope contains control characters");
      }
    }
    return Optional.of(normalized);
  }
}
