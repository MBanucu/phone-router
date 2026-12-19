package dev.mbanucu.phonerouter.core.graph;

/** Kind of block in the directory network graph. */
public enum GraphNodeKind {
  DEVICE("device"),
  GADGET("gadget"),
  SERVICE("service"),
  ROUTE("route"),
  LEASE("lease"),
  PROVIDER("provider"),
  PROCESS("process");

  private final String wireValue;

  GraphNodeKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static GraphNodeKind fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("node kind must not be null");
    }
    for (GraphNodeKind kind : values()) {
      if (kind.wireValue.equals(wireValue)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown node kind: " + wireValue);
  }
}
