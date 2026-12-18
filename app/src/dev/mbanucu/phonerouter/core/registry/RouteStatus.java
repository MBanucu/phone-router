package dev.mbanucu.phonerouter.core.registry;

/** Lifecycle state of a route. */
public enum RouteStatus implements WireValue {
  DRAFT("draft"),
  ACTIVE("active"),
  PAUSED("paused");

  private final String wireValue;

  RouteStatus(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static RouteStatus fromWire(String wireValue) {
    return WireValue.fromWire(RouteStatus.class, wireValue);
  }
}
