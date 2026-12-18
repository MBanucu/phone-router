package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.OwnershipConflictException;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.StaleGenerationException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Reconciles endpoint re-registrations after an agent reconnect without rotating unchanged tunnels.
 */
public final class ReconnectReconciler {
  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;

  public ReconnectReconciler(SqliteEndpointDao endpoints) {
    this(endpoints, System::currentTimeMillis);
  }

  public ReconnectReconciler(SqliteEndpointDao endpoints, LongSupplier clock) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  public ReconcileOutcome reconcile(RegisterEndpointMessage message, AdmittedAgent agent) {
    Objects.requireNonNull(message, "message");
    Objects.requireNonNull(agent, "agent");
    Endpoint claim = EndpointRegistrar.proposal(message, agent, clock.getAsLong());
    Optional<Endpoint> stored = endpoints.findByService(claim.service());
    if (stored.isEmpty()) {
      return new EndpointAdopted(endpoints.adopt(claim));
    }
    return reconcileStored(stored.get(), claim);
  }

  private ReconcileOutcome reconcileStored(Endpoint stored, Endpoint claim) {
    if (claim.generation() < stored.generation()) {
      throw new StaleGenerationException(claim.service(), claim.generation(), stored.generation());
    }
    if (claim.generation() > stored.generation()) {
      return new EndpointAdopted(endpoints.adopt(claim));
    }
    if (!stored.gadget().equals(claim.gadget())) {
      throw new OwnershipConflictException(
          claim.service(), claim.generation(), stored.gadget(), claim.gadget());
    }
    if (sameTunnel(stored, claim)) {
      return new EndpointKept(stored);
    }
    return new EndpointRotated(endpoints.flip(claim));
  }

  private static boolean sameTunnel(Endpoint stored, Endpoint claim) {
    return stored.provider() == claim.provider()
        && stored.tunnelOwner() == claim.tunnelOwner()
        && stored.endpoint().equals(claim.endpoint());
  }
}
