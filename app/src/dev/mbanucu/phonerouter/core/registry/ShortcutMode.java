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

  public static ShortcutMode fromWire(String wireValue) {
    return WireValue.fromWire(ShortcutMode.class, wireValue);
  }
}
