package dev.mbanucu.phonerouter.core.health;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Runs a service's ordered health strategy against one target: first-success stops at the first
 * passing probe, all-must-pass requires every probe to pass.
 */
public final class HealthProbeEvaluator {
  private final HealthProbeRegistry registry;

  public HealthProbeEvaluator(HealthProbeRegistry registry) {
    if (registry == null) {
      throw new IllegalArgumentException("registry must not be null");
    }
    this.registry = registry;
  }

  public HealthEvaluation evaluate(HealthProbeStrategy strategy, HealthTarget target) {
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    if (target == null) {
      throw new IllegalArgumentException("target must not be null");
    }
    List<HealthProbeOutcome> outcomes = new ArrayList<>();
    for (HealthProbeKind kind : strategy.probes()) {
      HealthProbeOutcome outcome = probeOutcome(kind, target);
      outcomes.add(outcome);
      if (strategy.mode() == HealthStrategyMode.FIRST_SUCCESS && outcome.passed()) {
        break;
      }
    }
    boolean healthy = isHealthy(strategy.mode(), outcomes);
    EndpointHealth health = healthy ? EndpointHealth.HEALTHY : EndpointHealth.UNHEALTHY;
    return new HealthEvaluation(health, outcomes, reason(strategy.mode(), outcomes, healthy));
  }

  private HealthProbeOutcome probeOutcome(HealthProbeKind kind, HealthTarget target) {
    Optional<HealthProbe> found = registry.find(kind);
    if (found.isEmpty()) {
      return new HealthProbeOutcome(kind, false, "not registered");
    }
    HealthProbe probe = found.get();
    if (probe.capabilities().targetType() != target.targetType()) {
      return new HealthProbeOutcome(
          kind, false, "target type " + target.targetType().wireValue() + " unsupported");
    }
    try {
      ProbeResult result = probe.probe(target);
      return new HealthProbeOutcome(kind, result.healthy(), result.detail());
    } catch (RuntimeException error) {
      return new HealthProbeOutcome(kind, false, "probe error" + errorSuffix(error));
    }
  }

  private static String errorSuffix(RuntimeException error) {
    String message = error.getMessage();
    if (message == null || message.isBlank()) {
      return "";
    }
    return ": " + message;
  }

  private static boolean isHealthy(HealthStrategyMode mode, List<HealthProbeOutcome> outcomes) {
    if (mode == HealthStrategyMode.FIRST_SUCCESS) {
      return outcomes.get(outcomes.size() - 1).passed();
    }
    return outcomes.stream().allMatch(HealthProbeOutcome::passed);
  }

  private static String reason(
      HealthStrategyMode mode, List<HealthProbeOutcome> outcomes, boolean healthy) {
    if (healthy) {
      if (mode == HealthStrategyMode.FIRST_SUCCESS) {
        return "healthy: " + outcomes.get(outcomes.size() - 1).kind().wireValue();
      }
      return "healthy: all passed ("
          + outcomes.stream()
              .map(outcome -> outcome.kind().wireValue())
              .collect(Collectors.joining(", "))
          + ")";
    }
    return "unhealthy: "
        + outcomes.stream()
            .filter(outcome -> !outcome.passed())
            .map(outcome -> outcome.kind().wireValue() + " (" + outcome.detail() + ")")
            .collect(Collectors.joining(", "));
  }
}
