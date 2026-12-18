package dev.mbanucu.phonerouter.core.registry;

/** Network path kind for a resolution candidate. */
public enum CandidateKind implements WireValue {
  LOOPBACK("loopback"),
  LAN("lan"),
  HOTSPOT("hotspot"),
  USB("usb"),
  OVERLAY("overlay"),
  TUNNEL("tunnel"),
  PROXY_FALLBACK("proxy-fallback");

  private final String wireValue;

  CandidateKind(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static CandidateKind fromWire(String wireValue) {
    return WireValue.fromWire(CandidateKind.class, wireValue);
  }
}
