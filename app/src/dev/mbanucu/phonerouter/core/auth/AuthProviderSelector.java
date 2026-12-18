package dev.mbanucu.phonerouter.core.auth;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Selects and authenticates through a surface's ordered auth provider chain, skipping unavailable,
 * unregistered or capability-rejecting providers and failing closed when no provider authenticates.
 */
public final class AuthProviderSelector {
  private final AuthProviderRegistry registry;

  public AuthProviderSelector(AuthProviderRegistry registry) {
    if (registry == null) {
      throw new IllegalArgumentException("registry must not be null");
    }
    this.registry = registry;
  }

  public AuthSelection select(AuthStrategy strategy, AuthRequest request) {
    return select(strategy, request, EnumSet.allOf(AuthProviderKind.class));
  }

  public AuthSelection select(
      AuthStrategy strategy, AuthRequest request, Set<AuthProviderKind> available) {
    requireSelectionInputs(strategy, request, available);
    List<AuthProvider> viable = new ArrayList<>();
    List<String> skipped = new ArrayList<>();
    for (AuthProviderKind kind : strategy.providers()) {
      Optional<String> rejection = rejection(kind, request, available);
      if (rejection.isPresent()) {
        skipped.add(kind.wireValue() + " (" + rejection.get() + ")");
      } else {
        viable.add(registry.require(kind));
      }
    }
    return new AuthSelection(viable, reason(viable, skipped));
  }

  public Optional<AuthIdentity> authenticate(AuthStrategy strategy, AuthRequest request) {
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    Set<AuthProviderKind> available = EnumSet.allOf(AuthProviderKind.class);
    for (AuthProviderKind kind : strategy.providers()) {
      if (rejection(kind, request, available).isPresent()) {
        continue;
      }
      try {
        Optional<AuthIdentity> identity = registry.require(kind).authenticate(request);
        if (identity != null && identity.isPresent()) {
          return identity;
        }
      } catch (RuntimeException error) {
        // A failing provider fails closed: try the next configured provider.
      }
    }
    return Optional.empty();
  }

  private static void requireSelectionInputs(
      AuthStrategy strategy, AuthRequest request, Set<AuthProviderKind> available) {
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    if (available == null) {
      throw new IllegalArgumentException("available must not be null");
    }
  }

  private Optional<String> rejection(
      AuthProviderKind kind, AuthRequest request, Set<AuthProviderKind> available) {
    if (!available.contains(kind)) {
      return Optional.of("unavailable");
    }
    Optional<AuthProvider> found = registry.find(kind);
    if (found.isEmpty()) {
      return Optional.of("not registered");
    }
    AuthProvider provider = found.get();
    AuthProviderCapabilities capabilities;
    try {
      capabilities = provider.capabilities();
    } catch (RuntimeException error) {
      return Optional.of("capabilities error" + errorSuffix(error));
    }
    if (capabilities == null) {
      return Optional.of("capabilities error: null capabilities");
    }
    if (!capabilities.available()) {
      return Optional.of("unavailable");
    }
    try {
      Optional<String> rejection = provider.rejection(request);
      if (rejection == null) {
        return Optional.of("rejection error: null rejection");
      }
      return rejection;
    } catch (RuntimeException error) {
      return Optional.of("rejection error" + errorSuffix(error));
    }
  }

  private static String errorSuffix(RuntimeException error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? "" : ": " + message;
  }

  private static String reason(List<AuthProvider> viable, List<String> skipped) {
    String decision =
        viable.isEmpty() ? "no viable provider" : "selected " + viable.get(0).kind().wireValue();
    if (skipped.isEmpty()) {
      return decision;
    }
    return decision + "; skipped " + String.join(", ", skipped);
  }
}
