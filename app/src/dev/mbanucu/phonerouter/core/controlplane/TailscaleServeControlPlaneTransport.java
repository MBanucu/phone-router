package dev.mbanucu.phonerouter.core.controlplane;

import dev.mbanucu.phonerouter.core.tunnel.TailscaleServeRunner;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;

/**
 * Built-in Tailscale serve control-plane plugin wrapping the existing tailscale serve runner. Only
 * the runner's observed health is read; the SPIs never start it.
 */
public final class TailscaleServeControlPlaneTransport implements ControlPlaneTransport {
  private static final ControlPlaneTransportCapabilities CAPABILITIES =
      new ControlPlaneTransportCapabilities(
          ControlPlaneReachability.TAILNET,
          true,
          true,
          false,
          "tailscale serve over the tailnet with a stable ts.net address");

  private final TunnelProviderPlugin runner;

  public TailscaleServeControlPlaneTransport() {
    this(TailscaleServeRunner.http());
  }

  public TailscaleServeControlPlaneTransport(TunnelProviderPlugin runner) {
    if (runner == null) {
      throw new IllegalArgumentException("runner must not be null");
    }
    this.runner = runner;
  }

  @Override
  public ControlPlaneTransportKind kind() {
    return ControlPlaneTransportKind.TAILSCALE_SERVE;
  }

  @Override
  public ControlPlaneTransportCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public ControlPlaneTransportStatus status() {
    return ControlPlaneTransportStatus.forRunner("tailscale serve", runner.health());
  }
}
