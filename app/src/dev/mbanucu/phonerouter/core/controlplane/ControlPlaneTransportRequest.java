package dev.mbanucu.phonerouter.core.controlplane;

/** Reachability requirements selection checks against control-plane transport capabilities. */
public record ControlPlaneTransportRequest(boolean requirePublic, boolean requireStableAddress) {

  public static ControlPlaneTransportRequest standard() {
    return new ControlPlaneTransportRequest(false, false);
  }

  public static ControlPlaneTransportRequest publicReachable() {
    return new ControlPlaneTransportRequest(true, false);
  }

  public static ControlPlaneTransportRequest stablePublic() {
    return new ControlPlaneTransportRequest(true, true);
  }
}
