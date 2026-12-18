package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.Optional;

/** Public endpoint produced by starting a tunnel provider plugin. */
public record TunnelEndpoint(TunnelProvider provider, String address, Optional<Long> expiresAt) {

  public TunnelEndpoint {
    ConcreteProvider.require(provider);
    if (address == null || address.isBlank()) {
      throw new IllegalArgumentException("address must not be blank");
    }
    if (expiresAt == null) {
      throw new IllegalArgumentException("expiresAt must not be null");
    }
    if (expiresAt.isPresent() && expiresAt.get() <= 0) {
      throw new IllegalArgumentException("expiresAt must be positive: " + expiresAt.get());
    }
    address = address.strip();
  }
}
