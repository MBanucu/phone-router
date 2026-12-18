package dev.mbanucu.phonerouter.core.auth;

import java.util.Objects;
import java.util.Optional;

/** Shared fail-closed base for capability-declared providers that are not implemented yet. */
abstract class UnavailableAuthProvider implements AuthProvider {
  private final AuthProviderCapabilities capabilities;

  UnavailableAuthProvider(boolean interactive, String description) {
    capabilities = new AuthProviderCapabilities(false, interactive, description);
  }

  @Override
  public final AuthProviderCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public final Optional<AuthIdentity> authenticate(AuthRequest request) {
    Objects.requireNonNull(request, "request");
    return Optional.empty();
  }

  @Override
  public final Optional<String> rejection(AuthRequest request) {
    Objects.requireNonNull(request, "request");
    return Optional.of("unavailable");
  }
}
