package dev.mbanucu.phonerouter.core.graph;

/** Kind of communication connection arrow in the directory network graph. */
public enum GraphConnectionKind {
  AGENT("agent"),
  RESOLVE("resolve"),
  ROUTE("route"),
  LEASE("lease"),
  TUNNEL("tunnel"),
  UPSTREAM("upstream"),
  PUBLISH("publish");

  private final String wireValue;

  GraphConnectionKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static GraphConnectionKind fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("connection kind must not be null");
    }
    for (GraphConnectionKind kind : values()) {
      if (kind.wireValue.equals(wireValue)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown connection kind: " + wireValue);
  }
}
