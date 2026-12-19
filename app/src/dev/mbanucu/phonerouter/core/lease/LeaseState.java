package dev.mbanucu.phonerouter.core.lease;

/** Lifecycle state of one endpoint lease generation owned by the directory. */
public enum LeaseState {
  STARTED("started"),
  REGISTERED("registered"),
  PUBLISHED("published"),
  PROBING("probing"),
  ACTIVE("active"),
  DRAINING("draining"),
  RETIRED("retired");

  private final String wireValue;

  LeaseState(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static LeaseState fromWire(String wireValue) {
    for (LeaseState state : values()) {
      if (state.wireValue.equals(wireValue)) {
        return state;
      }
    }
    throw new IllegalArgumentException("unknown lease state: " + wireValue);
  }
}
