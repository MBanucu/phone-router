package dev.mbanucu.phonerouter.core.registry;

/** Where a service or gadget runs. */
public enum Provider implements WireValue {
  PHONE_APPS("phone-apps"),
  TERMUX("termux"),
  NIXOS("nixos"),
  MUSE("Muse");

  private final String wireValue;

  Provider(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static Provider fromWire(String wireValue) {
    return WireValue.fromWire(Provider.class, wireValue);
  }
}
