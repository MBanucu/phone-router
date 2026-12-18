package dev.mbanucu.phonerouter.core.health;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.ArrayList;
import java.util.List;

/** Health verdict for one service target: health, per-probe outcomes and a reason. */
public record HealthEvaluation(
    EndpointHealth health, List<HealthProbeOutcome> outcomes, String reason) {

  public HealthEvaluation {
    if (health == null) {
      throw new IllegalArgumentException("health must not be null");
    }
    if (outcomes == null) {
      throw new IllegalArgumentException("outcomes must not be null");
    }
    List<HealthProbeOutcome> copied = new ArrayList<>();
    for (HealthProbeOutcome outcome : outcomes) {
      if (outcome == null) {
        throw new IllegalArgumentException("outcome must not be null");
      }
      copied.add(outcome);
    }
    outcomes = List.copyOf(copied);
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("reason must not be blank");
    }
    reason = reason.strip();
  }
}
