package dev.mbanucu.phonerouter.core.tunnel;

import java.time.Duration;
import java.util.Objects;

/** Capped exponential reconnect delay with jitter, matching the Go agent's 1 s to 30 s policy. */
public final class ReconnectBackoff {
  private static final Duration DEFAULT_INITIAL = Duration.ofSeconds(1);
  private static final Duration DEFAULT_MAX = Duration.ofSeconds(30);
  private static final double DEFAULT_MULTIPLIER = 2.0;
  private static final double DEFAULT_JITTER = 0.5;

  private final long initialMillis;
  private final long maxMillis;
  private final double multiplier;
  private final double jitter;

  public ReconnectBackoff(Duration initial, Duration max, double multiplier, double jitter) {
    Objects.requireNonNull(initial, "initial");
    Objects.requireNonNull(max, "max");
    if (initial.toMillis() <= 0) {
      throw new IllegalArgumentException("initial delay must be positive: " + initial);
    }
    if (max.toMillis() < initial.toMillis()) {
      throw new IllegalArgumentException(
          "max delay " + max + " must be at least initial delay " + initial);
    }
    if (!Double.isFinite(multiplier) || multiplier < 1.0) {
      throw new IllegalArgumentException("multiplier must be at least 1: " + multiplier);
    }
    if (!Double.isFinite(jitter) || jitter < 0.0 || jitter > 1.0) {
      throw new IllegalArgumentException("jitter must be between 0 and 1: " + jitter);
    }
    this.initialMillis = initial.toMillis();
    this.maxMillis = max.toMillis();
    this.multiplier = multiplier;
    this.jitter = jitter;
  }

  /** Production reconnect schedule: 1 s doubling to 30 s with 0.5 jitter. */
  public static ReconnectBackoff defaults() {
    return new ReconnectBackoff(DEFAULT_INITIAL, DEFAULT_MAX, DEFAULT_MULTIPLIER, DEFAULT_JITTER);
  }

  /**
   * Delay for one 1-based attempt scaled by {@code random} in [0,1] into {@code [base*(1-jitter),
   * base]}; the base doubles per attempt and is capped at the configured maximum.
   */
  public long delayMillis(int attempt, double random) {
    int normalizedAttempt = Math.max(1, attempt);
    double base = initialMillis * Math.pow(multiplier, normalizedAttempt - 1);
    if (!Double.isFinite(base) || base >= maxMillis) {
      base = maxMillis;
    }
    double clampedRandom = Double.isNaN(random) ? 0.0 : Math.max(0.0, Math.min(1.0, random));
    double scaled = base * (1.0 - jitter + jitter * clampedRandom);
    return Math.min(maxMillis, Math.max(1L, (long) scaled));
  }
}
