package dev.mbanucu.phonerouter.core.health;

/** Shape of the target a health probe checks. */
public enum ProbeTargetType {
  URL("url"),
  HOST_PORT("host-port"),
  PROCESS("process"),
  SCRIPT("script");

  private final String wireValue;

  ProbeTargetType(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static ProbeTargetType fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("target type must not be null");
    }
    for (ProbeTargetType type : values()) {
      if (type.wireValue.equals(wireValue)) {
        return type;
      }
    }
    throw new IllegalArgumentException("unknown target type wire value: " + wireValue);
  }
}
