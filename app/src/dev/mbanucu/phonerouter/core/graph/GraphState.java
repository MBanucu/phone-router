package dev.mbanucu.phonerouter.core.graph;

/** Lifecycle or connection state of a graph block or arrow. */
public enum GraphState {
  ACTIVE("active"),
  IDLE("idle"),
  CONNECTED("connected"),
  DISCONNECTED("disconnected"),
  EXPIRED("expired"),
  UNKNOWN("unknown");

  private final String wireValue;

  GraphState(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static GraphState fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("state must not be null");
    }
    for (GraphState state : values()) {
      if (state.wireValue.equals(wireValue)) {
        return state;
      }
    }
    throw new IllegalArgumentException("unknown graph state: " + wireValue);
  }
}
