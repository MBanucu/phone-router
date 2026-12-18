package dev.mbanucu.phonerouter.core.registry;

/** Whether resolution may offer local shortcut candidates. */
public enum ShortcutMode implements WireValue {
  AUTO("auto"),
  NEVER("never"),
  LOCAL_ONLY("local-only");

  private final String wireValue;

  ShortcutMode(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  /** Whether the service may use an ephemeral tunnel and return a public endpoint. */
  public boolean allowsTunnel() {
    return this != LOCAL_ONLY;
  }

  /** Whether local shortcut candidates, forwarding, mDNS and LAN exposure are allowed. */
  public boolean allowsLocalExposure() {
    return this != NEVER;
  }

  public static ShortcutMode fromWire(String wireValue) {
    return WireValue.fromWire(ShortcutMode.class, wireValue);
  }
}
