package dev.mbanucu.phonerouter.core.alert;

/** Delivery channel kind an alert plugin implements, stored as a stable lowercase wire value. */
public enum AlertChannelKind {
  ANDROID_NOTIFICATION("android-notification"),
  WEBHOOK("webhook"),
  EMAIL("email"),
  NTFY("ntfy"),
  LOG_ONLY("log-only");

  private final String wireValue;

  AlertChannelKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static AlertChannelKind fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("alert channel kind must not be null");
    }
    for (AlertChannelKind kind : values()) {
      if (kind.wireValue.equals(wireValue)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown alert channel kind: " + wireValue);
  }
}
