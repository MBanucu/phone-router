package dev.mbanucu.phonerouter.core.ui;

/** Visual tone of a canvas block derived from its directory graph state and health. */
public enum GraphCanvasTone {
  OK("ok"),
  WARNING("warning"),
  CRITICAL("critical"),
  MUTED("muted");

  private final String wireValue;

  GraphCanvasTone(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }
}
