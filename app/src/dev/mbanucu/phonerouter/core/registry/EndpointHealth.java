package dev.mbanucu.phonerouter.core.registry;

/** Last observed health of an endpoint. */
public enum EndpointHealth implements WireValue {
  HEALTHY("healthy"),
  UNHEALTHY("unhealthy"),
  UNKNOWN("unknown");

  private final String wireValue;

  EndpointHealth(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static EndpointHealth fromWire(String wireValue) {
    return WireValue.fromWire(EndpointHealth.class, wireValue);
  }
}
