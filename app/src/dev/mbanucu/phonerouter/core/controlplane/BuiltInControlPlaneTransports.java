package dev.mbanucu.phonerouter.core.controlplane;

import java.util.function.Supplier;

/** Production registration of the four existing control-plane paths behind the SPI. */
public final class BuiltInControlPlaneTransports {
  private BuiltInControlPlaneTransports() {}

  public static ControlPlaneTransportRegistry registry() {
    return registry(() ->
        ControlPlaneTransportStatus.unknown(
            "LAN directory listeners are managed by LanDirectoryServer"));
  }

  /** Builds the registry with a status supplier for the LAN directory listeners. */
  public static ControlPlaneTransportRegistry registry(
      Supplier<ControlPlaneTransportStatus> directLanStatus) {
    if (directLanStatus == null) {
      throw new IllegalArgumentException("directLanStatus must not be null");
    }
    ControlPlaneTransportRegistry registry = new ControlPlaneTransportRegistry();
    registry.register(new NgrokControlPlaneTransport());
    registry.register(new CloudflareQuickControlPlaneTransport());
    registry.register(new TailscaleServeControlPlaneTransport());
    registry.register(new DirectLanControlPlaneTransport(directLanStatus));
    return registry;
  }
}
