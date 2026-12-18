package dev.mbanucu.phonerouter.core.health;

import java.time.Duration;

/**
 * One health probe behind the health-probe SPI. Services select probes by kind and never name a
 * concrete probe class.
 */
public interface HealthProbe {
  Duration DEFAULT_TIMEOUT = Duration.ofSeconds(2);

  /** Concrete probe kind; probes are looked up by kind. */
  HealthProbeKind kind();

  HealthProbeCapabilities capabilities();

  /** Runs this probe against the target; an unhealthy target is a failed result, not an error. */
  ProbeResult probe(HealthTarget target);

  static int timeoutMillis(Duration timeout) {
    return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, timeout.toMillis()));
  }

  static <T extends HealthTarget> T requireTarget(HealthTarget target, Class<T> type) {
    if (type.isInstance(target)) {
      return type.cast(target);
    }
    throw new IllegalArgumentException("probe requires " + type.getSimpleName());
  }

  static String errorDetail(Exception error) {
    String message = error.getMessage();
    if (message == null || message.isBlank()) {
      return error.getClass().getSimpleName();
    }
    return message;
  }
}
