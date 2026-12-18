package dev.mbanucu.phonerouter.core.controlplane;

import java.util.function.Supplier;

/**
 * Built-in ngrok control-plane plugin wrapping the existing external Termux agent path
 * (scripts/ngrok-agent.sh). The app never starts ngrok itself; status is reported only.
 */
public final class NgrokControlPlaneTransport implements ControlPlaneTransport {
  private static final ControlPlaneTransportCapabilities CAPABILITIES =
      new ControlPlaneTransportCapabilities(
          ControlPlaneReachability.INTERNET,
          true,
          true,
          false,
          "external ngrok agent forwarding the configured base URL (scripts/ngrok-agent.sh)");

  private final Supplier<ControlPlaneTransportStatus> status;

  public NgrokControlPlaneTransport() {
    this(() ->
        ControlPlaneTransportStatus.unknown(
            "external ngrok agent path (scripts/ngrok-agent.sh); app never starts it"));
  }

  public NgrokControlPlaneTransport(Supplier<ControlPlaneTransportStatus> status) {
    if (status == null) {
      throw new IllegalArgumentException("status must not be null");
    }
    this.status = status;
  }

  @Override
  public ControlPlaneTransportKind kind() {
    return ControlPlaneTransportKind.NGROK;
  }

  @Override
  public ControlPlaneTransportCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public ControlPlaneTransportStatus status() {
    ControlPlaneTransportStatus current = status.get();
    if (current == null) {
      throw new IllegalStateException("ngrok status supplier returned null");
    }
    return current;
  }
}
