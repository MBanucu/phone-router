package dev.mbanucu.phonerouter.core.registry;

/** How callers authenticate to a routed service. */
public enum AuthMode implements WireValue {
  GATEWAY_LOGIN("gateway-login"),
  PER_SERVICE_TOKEN("per-service-token"),
  SERVICE_OWN_AUTH("service-own-auth"),
  PUBLIC("public");

  private final String wireValue;

  AuthMode(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static AuthMode fromWire(String wireValue) {
    return WireValue.fromWire(AuthMode.class, wireValue);
  }
}
