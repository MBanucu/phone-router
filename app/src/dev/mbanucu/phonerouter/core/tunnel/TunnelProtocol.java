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
}
