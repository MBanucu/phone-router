package dev.mbanucu.phonerouter.core.controlplane;

/** Control-plane transport that can make the directory reachable, stored as a stable wire value. */
public enum ControlPlaneTransportKind {
  NGROK("ngrok"),
  CLOUDFLARE_QUICK("cloudflare-quick"),
  TAILSCALE_SERVE("tailscale-serve"),
  DIRECT_LAN("direct-lan");

  private final String wireValue;

  ControlPlaneTransportKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static ControlPlaneTransportKind fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("control-plane transport kind must not be null");
    }
    for (ControlPlaneTransportKind kind : values()) {
      if (kind.wireValue.equals(wireValue)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown control-plane transport kind: " + wireValue);
  }
}
