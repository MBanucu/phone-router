package dev.mbanucu.phonerouter.core.health;

/** Outcome of one probe run: healthy or not, with a short detail explaining why. */
public record ProbeResult(boolean healthy, String detail) {

  public ProbeResult {
    if (detail == null || detail.isBlank()) {
      throw new IllegalArgumentException("detail must not be blank");
    }
    detail = detail.strip();
  }

  public static ProbeResult pass(String detail) {
    return new ProbeResult(true, detail);
  }

  public static ProbeResult fail(String detail) {
    return new ProbeResult(false, detail);
  }
}
