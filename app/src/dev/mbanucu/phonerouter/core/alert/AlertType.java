package dev.mbanucu.phonerouter.core.alert;

/** Operational condition that raises an alert, with the severity used for channel routing. */
public enum AlertType {
  ROTATION("rotation", AlertSeverity.INFO),
  FAILURE("failure", AlertSeverity.WARNING),
  LEAK("leak", AlertSeverity.CRITICAL);

  private final String wireValue;
  private final AlertSeverity severity;

  AlertType(String wireValue, AlertSeverity severity) {
    this.wireValue = wireValue;
    this.severity = severity;
  }

  public String wireValue() {
    return wireValue;
  }

  public AlertSeverity severity() {
    return severity;
  }

  public static AlertType fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("alert type must not be null");
    }
    for (AlertType type : values()) {
      if (type.wireValue.equals(wireValue)) {
        return type;
      }
    }
    throw new IllegalArgumentException("unknown alert type: " + wireValue);
  }
}
