package dev.mbanucu.phonerouter.core.health;

/** Health-check shape a probe implements, stored as a stable lowercase wire value. */
public enum HealthProbeKind {
  HTTP("http"),
  TCP("tcp"),
  SSH_BANNER("ssh-banner"),
  WEBSOCKET("websocket"),
  PROCESS_ALIVE("process-alive"),
  SCRIPT("script");

  private final String wireValue;

  HealthProbeKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static HealthProbeKind fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("probe kind must not be null");
    }
    for (HealthProbeKind kind : values()) {
      if (kind.wireValue.equals(wireValue)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown probe kind wire value: " + wireValue);
  }
}
