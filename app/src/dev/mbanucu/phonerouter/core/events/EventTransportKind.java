package dev.mbanucu.phonerouter.core.events;

/** Delivery shape an event transport implements, stored as a stable lowercase wire value. */
public enum EventTransportKind {
  WSS("wss"),
  SSE("sse"),
  WEBHOOK("webhook"),
  PULL("pull");

  private final String wireValue;

  EventTransportKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static EventTransportKind fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("event transport kind must not be null");
    }
    for (EventTransportKind kind : values()) {
      if (kind.wireValue.equals(wireValue)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown event transport kind: " + wireValue);
  }
}
