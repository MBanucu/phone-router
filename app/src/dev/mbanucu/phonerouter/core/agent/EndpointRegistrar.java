package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Turns a register endpoint message from an admitted gadget into a fenced registry flip. */
public final class EndpointRegistrar {
  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;

  public EndpointRegistrar(SqliteEndpointDao endpoints) {
    this(endpoints, System::currentTimeMillis);
  }

  public EndpointRegistrar(SqliteEndpointDao endpoints, LongSupplier clock) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  public Endpoint register(RegisterEndpointMessage message, AdmittedAgent agent) {
    Objects.requireNonNull(message, "message");
    Objects.requireNonNull(agent, "agent");
    return endpoints.flip(proposal(message, agent, clock.getAsLong()));
  }

  static Endpoint proposal(RegisterEndpointMessage message, AdmittedAgent agent, long issuedAt) {
    return new Endpoint(
        message.service(),
        agent.gadget(),
        message.provider(),
        agent.tunnelOwner(),
        message.endpoint(),
        agent.lease().generation(),
        issuedAt,
        message.expiresAt(),
        EndpointHealth.UNKNOWN,
        agent.lease().rotateBy(),
        Optional.empty(),
        message.candidates());
  }
}
