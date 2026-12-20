package dev.mbanucu.phonerouter.core.ui;

/** One point of an arrow path in density-independent diagram units. */
public record DiagramPoint(float x, float y) {
  public DiagramPoint {
    if (!Float.isFinite(x) || !Float.isFinite(y)) {
      throw new IllegalArgumentException("diagram point must be finite: " + x + "," + y);
    }
  }
}
