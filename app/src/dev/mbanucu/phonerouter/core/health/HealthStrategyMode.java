package dev.mbanucu.phonerouter.core.health;

/** How a service combines its ordered health probes into one health verdict. */
public enum HealthStrategyMode {
  FIRST_SUCCESS("first-success"),
  ALL_MUST_PASS("all-must-pass");

  private final String wireValue;

  HealthStrategyMode(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static HealthStrategyMode fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("mode must not be null");
    }
    for (HealthStrategyMode mode : values()) {
      if (mode.wireValue.equals(wireValue)) {
        return mode;
      }
    }
    throw new IllegalArgumentException("unknown mode wire value: " + wireValue);
  }
}
