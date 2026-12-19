package dev.mbanucu.phonerouter.core.graph;

/** Direction of a communication arrow between two graph blocks. */
public enum GraphDirection {
  FORWARD("forward"),
  BIDIRECTIONAL("bidirectional");

  private final String wireValue;

  GraphDirection(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static GraphDirection fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("direction must not be null");
    }
    for (GraphDirection direction : values()) {
      if (direction.wireValue.equals(wireValue)) {
        return direction;
      }
    }
    throw new IllegalArgumentException("unknown graph direction: " + wireValue);
  }
}
