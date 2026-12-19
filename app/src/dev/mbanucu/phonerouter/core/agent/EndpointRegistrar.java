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
  private final long leaseMillis;

  public EndpointRegistrar(SqliteEndpointDao endpoints) {
    this(endpoints, System::currentTimeMillis, ManifestAdmission.DEFAULT_LEASE_MILLIS);
  }

  public EndpointRegistrar(SqliteEndpointDao endpoints, LongSupplier clock) {
    this(endpoints, clock, ManifestAdmission.DEFAULT_LEASE_MILLIS);
  }

  public EndpointRegistrar(SqliteEndpointDao endpoints, LongSupplier clock, long leaseMillis) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.clock = Objects.requireNonNull(clock, "clock");
    if (leaseMillis <= 0) {
      throw new IllegalArgumentException("leaseMillis must be positive: " + leaseMillis);
    }
    this.leaseMillis = leaseMillis;
  }

  public Endpoint register(RegisterEndpointMessage message, AdmittedAgent agent) {
    Objects.requireNonNull(message, "message");
    Objects.requireNonNull(agent, "agent");
    long issuedAt = clock.getAsLong();
    return endpoints.flip(proposal(message, agent, issuedAt, leaseExpiresAt(agent, issuedAt)));
  }

  static Endpoint proposal(RegisterEndpointMessage message, AdmittedAgent agent, long issuedAt) {
    return proposal(message, agent, issuedAt, agent.lease().rotateBy());
  }

  private static Endpoint proposal(
      RegisterEndpointMessage message, AdmittedAgent agent, long issuedAt, long leaseExpiresAt) {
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
        leaseExpiresAt,
        Optional.empty(),
        message.candidates());
  }

  private long leaseExpiresAt(AdmittedAgent agent, long issuedAt) {
    long renewed;
    try {
      renewed = Math.addExact(issuedAt, leaseMillis);
    } catch (ArithmeticException overflow) {
      renewed = Long.MAX_VALUE;
    }
    return Math.max(agent.lease().rotateBy(), renewed);
  }
}
