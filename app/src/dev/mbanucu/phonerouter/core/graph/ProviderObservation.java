package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import java.util.Optional;

/** Observed capabilities and health of one registered tunnel provider. */
public record ProviderObservation(
    TunnelProvider provider, Optional<TunnelCapabilities> capabilities, EndpointHealth health) {

  public ProviderObservation {
    GraphValidation.require(provider, "provider");
    if (provider == TunnelProvider.AUTO) {
      throw new IllegalArgumentException("provider observation must be concrete");
    }
    GraphValidation.require(capabilities, "capabilities");
    GraphValidation.require(health, "health");
  }
}
