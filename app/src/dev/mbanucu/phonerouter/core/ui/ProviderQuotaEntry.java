package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import java.util.Objects;
import java.util.Optional;

/** One provider's active tunnel usage joined with its capability descriptor when registered. */
public record ProviderQuotaEntry(
    String provider, int activeServices, Optional<TunnelCapabilities> capabilities) {
  public ProviderQuotaEntry {
    if (provider == null || provider.isBlank()) {
      throw new IllegalArgumentException("provider must not be blank");
    }
    if (activeServices < 0) {
      throw new IllegalArgumentException("activeServices must not be negative: " + activeServices);
    }
    capabilities = Objects.requireNonNull(capabilities, "capabilities");
  }
}
