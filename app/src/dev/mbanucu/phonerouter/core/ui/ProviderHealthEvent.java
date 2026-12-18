package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.Objects;

/** One observed provider health transition in the current app session. */
public record ProviderHealthEvent(long observedAt, EndpointHealth health) {
  public ProviderHealthEvent {
    if (observedAt < 0) {
      throw new IllegalArgumentException("observedAt must not be negative: " + observedAt);
    }
    Objects.requireNonNull(health, "health");
  }
}
