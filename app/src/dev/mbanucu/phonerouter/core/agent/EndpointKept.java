package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Endpoint;

/** Stored endpoint already matches the re-registration; its generation stays unchanged. */
public record EndpointKept(Endpoint endpoint) implements ReconcileOutcome {
  public EndpointKept {
    if (endpoint == null) {
      throw new IllegalArgumentException("endpoint must not be null");
    }
  }
}
