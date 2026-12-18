package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Endpoint;

/** Re-registration changed the tunnel for one service, so its generation advanced by one. */
public record EndpointRotated(Endpoint endpoint) implements ReconcileOutcome {
  public EndpointRotated {
    if (endpoint == null) {
      throw new IllegalArgumentException("endpoint must not be null");
    }
  }
}
