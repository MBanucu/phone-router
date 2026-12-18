package dev.mbanucu.phonerouter.core.alert;

/** Outcome of firing one alert: accepted for async delivery or rejected with a safe reason. */
public record AlertFireResult(boolean accepted, String reason) {
  public AlertFireResult {
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("reason must not be blank");
    }
    reason = reason.strip();
  }
}
