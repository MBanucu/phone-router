package dev.mbanucu.phonerouter.core.alert;

/** Alert severity used to route alerts to channels. */
public enum AlertSeverity {
  INFO("info"),
  WARNING("warning"),
  CRITICAL("critical");

  private final String wireValue;

  AlertSeverity(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static AlertSeverity fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("alert severity must not be null");
    }
    for (AlertSeverity severity : values()) {
      if (severity.wireValue.equals(wireValue)) {
        return severity;
      }
    }
    throw new IllegalArgumentException("unknown alert severity: " + wireValue);
  }
}
