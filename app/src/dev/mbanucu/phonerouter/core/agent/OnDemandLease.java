package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;

/** One endpoint lease returned by a publisher for a directory name; never persisted by B. */
public record OnDemandLease(
    String service, TunnelProvider provider, String endpoint, long generation, long expiresAt) {

  public OnDemandLease {
    RegistryValidation.requireHostname(service, "service");
    if (provider == null || provider == TunnelProvider.AUTO) {
      throw new IllegalArgumentException("provider must be a concrete tunnel provider");
    }
    RegistryValidation.requireAddress(endpoint, "endpoint");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    if (expiresAt <= 0) {
      throw new IllegalArgumentException("expiresAt must be positive: " + expiresAt);
    }
  }
}
