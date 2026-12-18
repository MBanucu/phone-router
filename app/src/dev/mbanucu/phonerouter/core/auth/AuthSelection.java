package dev.mbanucu.phonerouter.core.auth;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Provider selection outcome: viable providers in fallback order plus a reason. */
public record AuthSelection(List<AuthProvider> viableProviders, String reason) {

  public AuthSelection {
    if (viableProviders == null) {
      throw new IllegalArgumentException("viableProviders must not be null");
    }
    List<AuthProvider> ordered = new ArrayList<>();
    for (AuthProvider provider : viableProviders) {
      if (provider == null) {
        throw new IllegalArgumentException("viable provider must not be null");
      }
      ordered.add(provider);
    }
    viableProviders = List.copyOf(ordered);
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("reason must not be blank");
    }
    reason = reason.strip();
  }

  public Optional<AuthProvider> chosen() {
    return viableProviders.isEmpty() ? Optional.empty() : Optional.of(viableProviders.get(0));
  }
}
