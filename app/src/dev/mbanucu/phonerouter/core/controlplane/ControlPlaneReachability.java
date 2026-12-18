package dev.mbanucu.phonerouter.core.controlplane;

/** Network scope from which a control-plane transport makes the directory reachable. */
public enum ControlPlaneReachability {
  INTERNET("internet"),
  TAILNET("tailnet"),
  LAN("lan");

  private final String wireValue;

  ControlPlaneReachability(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }
}
