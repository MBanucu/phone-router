package dev.mbanucu.phonerouter.core.registry;

/** Tunnel provider used for an endpoint, or auto-selected for a route. */
public enum TunnelProvider implements WireValue {
  AUTO("auto"),
  CLOUDFLARE_QUICK("cloudflare-quick"),
  PINGGY("pinggy"),
  LOCALHOST_RUN("localhost-run"),
  SERVEO("serveo"),
  BORE("bore"),
  ZROK("zrok"),
  TAILSCALE_FUNNEL("tailscale-funnel"),
  TAILSCALE_SERVE("tailscale-serve"),
  NGROK_DIRECT("ngrok-direct");

  private final String wireValue;

  TunnelProvider(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static TunnelProvider fromWire(String wireValue) {
    return WireValue.fromWire(TunnelProvider.class, wireValue);
  }
}
