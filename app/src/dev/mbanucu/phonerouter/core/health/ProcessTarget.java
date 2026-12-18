package dev.mbanucu.phonerouter.core.health;

/** Process-id target for the process-alive probe. */
public record ProcessTarget(String service, long processId) implements HealthTarget {

  public ProcessTarget {
    service = HealthTarget.requireService(service);
    if (processId <= 0) {
      throw new IllegalArgumentException("processId must be positive: " + processId);
    }
  }

  @Override
  public ProbeTargetType targetType() {
    return ProbeTargetType.PROCESS;
  }
}
