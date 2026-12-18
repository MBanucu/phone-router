package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.LeaseUpdate;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Extends an active tunnel lease from agent heartbeats. */
public final class LeaseHeartbeat {
  private final SqliteEndpointDao endpoints;
  private final long leaseMillis;
  private final LongSupplier clock;

  public LeaseHeartbeat(SqliteEndpointDao endpoints) {
    this(endpoints, ManifestAdmission.DEFAULT_LEASE_MILLIS, System::currentTimeMillis);
  }

  public LeaseHeartbeat(SqliteEndpointDao endpoints, long leaseMillis, LongSupplier clock) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    if (leaseMillis <= 0) {
      throw new IllegalArgumentException("leaseMillis must be positive: " + leaseMillis);
    }
    this.leaseMillis = leaseMillis;
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /** Renews the lease of the current generation; empty when the lease is stale or expired. */
  public Optional<Endpoint> renew(HeartbeatMessage heartbeat) {
    Objects.requireNonNull(heartbeat, "heartbeat");
    long now = clock.getAsLong();
    return endpoints.renewLease(
        heartbeat.service(),
        heartbeat.generation(),
        new LeaseUpdate(heartbeat.health(), now, now + leaseMillis));
  }
}
