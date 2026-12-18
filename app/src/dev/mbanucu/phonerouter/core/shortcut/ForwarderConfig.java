package dev.mbanucu.phonerouter.core.shortcut;

import java.time.Duration;

/** Bounded connection limit, idle timeout and log sink for the LAN forwarder. */
public record ForwarderConfig(int maxConnections, Duration idleTimeout, ForwarderLog log) {
  public static final int DEFAULT_MAX_CONNECTIONS = 16;
  public static final Duration DEFAULT_IDLE_TIMEOUT = Duration.ofSeconds(60);

  public ForwarderConfig {
    if (maxConnections < 1) {
      throw new IllegalArgumentException("maxConnections must be positive: " + maxConnections);
    }
    if (idleTimeout == null || idleTimeout.isZero() || idleTimeout.isNegative()) {
      throw new IllegalArgumentException("idleTimeout must be positive: " + idleTimeout);
    }
    if (log == null) {
      throw new IllegalArgumentException("log must not be null");
    }
  }

  public static ForwarderConfig defaults(ForwarderLog log) {
    return new ForwarderConfig(DEFAULT_MAX_CONNECTIONS, DEFAULT_IDLE_TIMEOUT, log);
  }

  public long idleTimeoutMillis() {
    long millis = idleTimeout.toMillis();
    return Math.max(1L, Math.min(millis, Integer.MAX_VALUE));
  }
}
