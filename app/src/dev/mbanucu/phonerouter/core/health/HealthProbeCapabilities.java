package dev.mbanucu.phonerouter.core.health;

import java.time.Duration;

/** Capability descriptor of one health probe: target shape, timeout and what it checks. */
public record HealthProbeCapabilities(
    ProbeTargetType targetType, Duration timeout, String description) {

  public HealthProbeCapabilities {
    if (targetType == null) {
      throw new IllegalArgumentException("targetType must not be null");
    }
    if (timeout == null || timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("timeout must be positive: " + timeout);
    }
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description must not be blank");
    }
    description = description.strip();
  }
}
