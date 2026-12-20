package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphState;

/** Visual tone for a graph block or arrow derived from its lifecycle/connection state. */
public enum GraphStateTone {
  LIVE("live"),
  IDLE("idle"),
  FAILED("failed"),
  UNKNOWN("unknown");

  private final String wireValue;

  GraphStateTone(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static GraphStateTone of(GraphState state) {
    if (state == null) {
      throw new IllegalArgumentException("state must not be null");
    }
    switch (state) {
      case ACTIVE:
      case CONNECTED:
        return LIVE;
      case IDLE:
        return IDLE;
      case DISCONNECTED:
      case EXPIRED:
        return FAILED;
      case UNKNOWN:
        return UNKNOWN;
      default:
        throw new IllegalArgumentException("unknown graph state: " + state);
    }
  }
}
