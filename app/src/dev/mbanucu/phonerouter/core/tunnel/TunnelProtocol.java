package dev.mbanucu.phonerouter.core.tunnel;

/** Transport protocol a tunnel provider can carry. */
public enum TunnelProtocol {
  HTTP("http"),
  TCP("tcp"),
  UDP("udp");

  private final String wireValue;

  TunnelProtocol(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static TunnelProtocol fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("protocol must not be null");
    }
    for (TunnelProtocol protocol : values()) {
      if (protocol.wireValue.equals(wireValue)) {
        return protocol;
      }
    }
    throw new IllegalArgumentException("unknown protocol wire value: " + wireValue);
  }
}
