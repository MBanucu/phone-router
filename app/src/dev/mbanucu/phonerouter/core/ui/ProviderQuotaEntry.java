package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import java.util.Objects;
import java.util.Optional;

/** One provider's active tunnel usage joined with its health and capability descriptor. */
public record ProviderQuotaEntry(
    String provider,
    int activeServices,
    Optional<TunnelCapabilities> capabilities,
    EndpointHealth health) {

  public ProviderQuotaEntry(
      String provider, int activeServices, Optional<TunnelCapabilities> capabilities) {
    this(provider, activeServices, capabilities, EndpointHealth.UNKNOWN);
  }

  public ProviderQuotaEntry {
    if (provider == null || provider.isBlank()) {
      throw new IllegalArgumentException("provider must not be blank");
    }
    if (activeServices < 0) {
      throw new IllegalArgumentException("activeServices must not be negative: " + activeServices);
    }
    capabilities = Objects.requireNonNull(capabilities, "capabilities");
    health = Objects.requireNonNull(health, "health");
  }
}
