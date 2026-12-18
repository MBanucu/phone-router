package dev.mbanucu.phonerouter.core.controlplane;

import dev.mbanucu.phonerouter.core.tunnel.CloudflaredRunner;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;

/**
 * Built-in Cloudflare Quick control-plane plugin wrapping the existing cloudflared runner. Only the
 * runner's observed health is read; the SPIs never start it.
 */
public final class CloudflareQuickControlPlaneTransport implements ControlPlaneTransport {
  private static final ControlPlaneTransportCapabilities CAPABILITIES =
      new ControlPlaneTransportCapabilities(
          ControlPlaneReachability.INTERNET,
          false,
          false,
          true,
          "cloudflared quick tunnel; random trycloudflare.com address published via DNS TXT");

  private final TunnelProviderPlugin runner;

  public CloudflareQuickControlPlaneTransport() {
    this(new CloudflaredRunner());
  }

  public CloudflareQuickControlPlaneTransport(TunnelProviderPlugin runner) {
    if (runner == null) {
      throw new IllegalArgumentException("runner must not be null");
    }
    this.runner = runner;
  }

  @Override
  public ControlPlaneTransportKind kind() {
    return ControlPlaneTransportKind.CLOUDFLARE_QUICK;
  }

  @Override
  public ControlPlaneTransportCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public ControlPlaneTransportStatus status() {
    return ControlPlaneTransportStatus.forRunner("cloudflared", runner.health());
  }
}
