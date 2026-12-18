package dev.mbanucu.phonerouter.core.health;

/** Result of one configured probe inside a health evaluation. */
public record HealthProbeOutcome(HealthProbeKind kind, boolean passed, String detail) {

  public HealthProbeOutcome {
    if (kind == null) {
      throw new IllegalArgumentException("kind must not be null");
    }
    if (detail == null || detail.isBlank()) {
      throw new IllegalArgumentException("detail must not be blank");
    }
    detail = detail.strip();
  }
}
