package dev.mbanucu.phonerouter.core.controlplane;

import java.util.function.Supplier;

/**
 * Built-in direct-LAN control-plane plugin wrapping the existing LAN directory listeners. Status is
 * supplied by the running LAN directory wiring; this plugin never binds or exposes anything itself.
 */
public final class DirectLanControlPlaneTransport implements ControlPlaneTransport {
  private static final ControlPlaneTransportCapabilities CAPABILITIES =
      new ControlPlaneTransportCapabilities(
          ControlPlaneReachability.LAN,
          false,
          false,
          false,
          "LAN directory listeners on private hotspot/Wi-Fi/USB addresses");

  private final Supplier<ControlPlaneTransportStatus> status;

  public DirectLanControlPlaneTransport() {
    this(() ->
        ControlPlaneTransportStatus.unknown(
            "LAN directory listeners are managed by LanDirectoryServer"));
  }

  public DirectLanControlPlaneTransport(Supplier<ControlPlaneTransportStatus> status) {
    if (status == null) {
      throw new IllegalArgumentException("status must not be null");
    }
    this.status = status;
  }

  @Override
  public ControlPlaneTransportKind kind() {
    return ControlPlaneTransportKind.DIRECT_LAN;
  }

  @Override
  public ControlPlaneTransportCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public ControlPlaneTransportStatus status() {
    ControlPlaneTransportStatus current = status.get();
    if (current == null) {
      throw new IllegalStateException("direct-LAN status supplier returned null");
    }
    return current;
  }
}
