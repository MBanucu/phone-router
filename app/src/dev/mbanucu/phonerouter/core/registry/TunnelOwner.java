package dev.mbanucu.phonerouter.core.registry;

/** Who runs the tunnel for a service. */
public enum TunnelOwner implements WireValue {
  SUPERVISED("supervised"),
  SERVICE("service"),
  PHONE("phone");

  private final String wireValue;

  TunnelOwner(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static TunnelOwner fromWire(String wireValue) {
    return WireValue.fromWire(TunnelOwner.class, wireValue);
  }
}
