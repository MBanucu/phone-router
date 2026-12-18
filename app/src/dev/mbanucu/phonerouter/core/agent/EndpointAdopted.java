package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Endpoint;

/** The registry was behind the live agent, so it stores the claimed generation unchanged. */
public record EndpointAdopted(Endpoint endpoint) implements ReconcileOutcome {
  public EndpointAdopted {
    if (endpoint == null) {
      throw new IllegalArgumentException("endpoint must not be null");
    }
  }
}
