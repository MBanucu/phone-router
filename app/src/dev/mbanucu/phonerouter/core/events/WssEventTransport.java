package dev.mbanucu.phonerouter.core.events;

/** Built-in WebSocket transport plugin wrapping /_events and its endpoint.ack delivery receipts. */
public final class WssEventTransport implements EventTransport {
  private static final EventTransportCapabilities CAPABILITIES =
      new EventTransportCapabilities(
          true, true, true, "WebSocket /_events live push with endpoint.ack receipts");

  @Override
  public EventTransportKind kind() {
    return EventTransportKind.WSS;
  }

  @Override
  public EventTransportCapabilities capabilities() {
    return CAPABILITIES;
  }
}
