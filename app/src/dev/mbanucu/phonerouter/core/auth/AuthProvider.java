package dev.mbanucu.phonerouter.core.auth;

import java.util.Optional;

/**
 * One authentication method behind the AuthProvider SPI. Surfaces select providers by kind through
 * {@link AuthProviderRegistry} and never name a concrete provider class. Unavailable providers must
 * declare it in their capabilities and reject every attempt.
 */
public interface AuthProvider {
  AuthProviderKind kind();

  AuthProviderCapabilities capabilities();

  /**
   * Authenticates one request; empty means credentials were absent or invalid. Implementations must
   * never authenticate when {@link #capabilities()} reports unavailable.
   */
  Optional<AuthIdentity> authenticate(AuthRequest request);

  /**
   * Returns why this provider cannot authenticate the request, or empty when it can attempt to. An
   * exception thrown here is treated as a rejection by the selector.
   */
  default Optional<String> rejection(AuthRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    if (!capabilities().available()) {
      return Optional.of("unavailable");
    }
    return Optional.empty();
  }
}
