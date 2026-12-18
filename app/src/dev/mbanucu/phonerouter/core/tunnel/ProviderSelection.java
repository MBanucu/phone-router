package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Provider selection outcome: viable providers in failover order (the chosen one first) and a
 * human-readable reason that is also written to the audit log.
 */
public record ProviderSelection(List<TunnelProvider> viableProviders, String reason) {

  public ProviderSelection {
    if (viableProviders == null) {
      throw new IllegalArgumentException("viableProviders must not be null");
    }
    List<TunnelProvider> ordered = new ArrayList<>();
    for (TunnelProvider provider : viableProviders) {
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

  public Optional<TunnelProvider> chosen() {
    return viableProviders.isEmpty() ? Optional.empty() : Optional.of(viableProviders.get(0));
  }
}
