package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Endpoint;

/** Result of reconciling one re-registered endpoint against the stored registry row. */
public sealed interface ReconcileOutcome permits EndpointKept, EndpointRotated, EndpointAdopted {
  Endpoint endpoint();
}
