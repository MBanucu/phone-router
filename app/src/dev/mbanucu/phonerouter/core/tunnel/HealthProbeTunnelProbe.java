package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.health.BuiltInHealthProbes;
import dev.mbanucu.phonerouter.core.health.HealthEvaluation;
import dev.mbanucu.phonerouter.core.health.HealthProbeEvaluator;
import dev.mbanucu.phonerouter.core.health.HealthProbeRegistry;
import dev.mbanucu.phonerouter.core.health.HealthProbeStrategy;
import dev.mbanucu.phonerouter.core.health.HealthTarget;
import dev.mbanucu.phonerouter.core.health.HostPortTarget;
import dev.mbanucu.phonerouter.core.health.UrlTarget;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

/**
 * Through-tunnel health probe backed by the {@code HealthProbe} SPI: selects the configured probe
 * strategy by endpoint scheme and evaluates it with the same timeout/retry loop as before.
 */
public final class HealthProbeTunnelProbe implements TunnelHealthProbe {
  private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
  private static final Duration DEFAULT_RETRY_DELAY = Duration.ofSeconds(2);
  private static final int DEFAULT_ATTEMPTS = 5;
  private static final String TARGET_SERVICE = "tunnel";

  private final HealthProbeRegistry registry;
  private final TunnelHealthStrategies strategies;
  private final HealthProbeEvaluator evaluator;
  private final Duration retryDelay;
  private final int attempts;

  public static HealthProbeTunnelProbe production() {
    return new HealthProbeTunnelProbe(
        BuiltInHealthProbes.tunnelRegistry(DEFAULT_TIMEOUT),
        TunnelHealthStrategies.defaults(),
        DEFAULT_RETRY_DELAY,
        DEFAULT_ATTEMPTS);
  }

  public HealthProbeTunnelProbe(
      HealthProbeRegistry registry,
      TunnelHealthStrategies strategies,
      Duration retryDelay,
      int attempts) {
    if (registry == null) {
      throw new IllegalArgumentException("registry must not be null");
    }
    if (strategies == null) {
      throw new IllegalArgumentException("strategies must not be null");
    }
    if (retryDelay == null || retryDelay.isNegative()) {
      throw new IllegalArgumentException("retryDelay must not be negative: " + retryDelay);
    }
    if (attempts < 1) {
      throw new IllegalArgumentException("attempts must be at least 1: " + attempts);
    }
    this.registry = registry;
    this.strategies = strategies;
    this.evaluator = new HealthProbeEvaluator(registry);
    this.retryDelay = retryDelay;
    this.attempts = attempts;
  }

  public HealthProbeRegistry registry() {
    return registry;
  }

  public TunnelHealthStrategies strategies() {
    return strategies;
  }

  @Override
  public boolean isHealthy(String address) {
    return isHealthy(TARGET_SERVICE, address);
  }

  @Override
  public boolean isHealthy(String service, String address) {
    if (address == null || address.isBlank()) {
      throw new IllegalArgumentException("address must not be blank");
    }
    Optional<ProbeAttempt> attempt = probeAttempt(service, address);
    if (attempt.isEmpty()) {
      return false;
    }
    for (int attemptNumber = 1; attemptNumber <= attempts; attemptNumber++) {
      if (evaluate(attempt.get())) {
        return true;
      }
      if (attemptNumber < attempts && !sleep(retryDelay)) {
        return false;
      }
    }
    return false;
  }

  private Optional<ProbeAttempt> probeAttempt(String service, String address) {
    URI uri;
    try {
      uri = URI.create(address);
    } catch (IllegalArgumentException malformed) {
      return Optional.empty();
    }
    String scheme = uri.getScheme();
    if (scheme == null) {
      return Optional.empty();
    }
    String normalized = scheme.toLowerCase(Locale.ROOT);
    Optional<HealthProbeStrategy> strategy = strategies.forScheme(normalized);
    if (strategy.isEmpty()) {
      return Optional.empty();
    }
    try {
      if (normalized.equals("http") || normalized.equals("https")) {
        return Optional.of(new ProbeAttempt(strategy.get(), new UrlTarget(service, address)));
      }
      if (normalized.equals("tcp")) {
        String host = uri.getHost();
        int port = uri.getPort();
        if (host == null || host.isBlank() || port < 1 || port > 65535) {
          return Optional.empty();
        }
        return Optional.of(
            new ProbeAttempt(strategy.get(), new HostPortTarget(service, host, port)));
      }
    } catch (IllegalArgumentException invalidTarget) {
      return Optional.empty();
    }
    return Optional.empty();
  }

  private boolean evaluate(ProbeAttempt attempt) {
    HealthEvaluation evaluation = evaluator.evaluate(attempt.strategy(), attempt.target());
    return evaluation.health() == EndpointHealth.HEALTHY;
  }

  private static boolean sleep(Duration delay) {
    if (delay.isZero()) {
      return true;
    }
    try {
      Thread.sleep(delay.toMillis());
      return true;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private record ProbeAttempt(HealthProbeStrategy strategy, HealthTarget target) {}
}
