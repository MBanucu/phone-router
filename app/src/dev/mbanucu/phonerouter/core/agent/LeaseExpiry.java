package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Withdraws endpoints whose tunnel lease has expired. */
public final class LeaseExpiry {
  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;

  public LeaseExpiry(SqliteEndpointDao endpoints) {
    this(endpoints, System::currentTimeMillis);
  }

  public LeaseExpiry(SqliteEndpointDao endpoints, LongSupplier clock) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /** Removes expired endpoints and returns how many were withdrawn. */
  public int withdrawExpired() {
    return withdrawExpired(clock.getAsLong());
  }

  /** Removes endpoints expired at {@code now} and returns how many were withdrawn. */
  public int withdrawExpired(long now) {
    return endpoints.withdrawExpired(now);
  }
}
