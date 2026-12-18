package dev.mbanucu.phonerouter.core.registry;

/** How endpoint updates reach subscribers. */
public enum UpdateMode implements WireValue {
  PUSH_PULL("push-pull"),
  PULL_ONLY("pull-only"),
  PUSH_WEBHOOK("push-webhook");

  private final String wireValue;

  UpdateMode(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static UpdateMode fromWire(String wireValue) {
    return WireValue.fromWire(UpdateMode.class, wireValue);
  }
}
