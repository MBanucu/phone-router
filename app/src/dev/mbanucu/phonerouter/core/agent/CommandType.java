package dev.mbanucu.phonerouter.core.agent;

/** Commands the phone can order to the owner of a service tunnel. */
public enum CommandType {
  ROTATE_NOW("rotate-now"),
  TEARDOWN("teardown"),
  REVOKE("revoke"),
  SUPERVISE("supervise");

  private final String wireValue;

  CommandType(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static CommandType fromWire(String wireValue) {
    for (CommandType type : values()) {
      if (type.wireValue.equals(wireValue)) {
        return type;
      }
    }
    throw new IllegalArgumentException("unknown command: " + wireValue);
  }
}
