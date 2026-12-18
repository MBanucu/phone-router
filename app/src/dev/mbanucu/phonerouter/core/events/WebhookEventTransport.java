package dev.mbanucu.phonerouter.core.events;

/** Built-in webhook transport plugin wrapping signed event POSTs with public-only payloads. */
public final class WebhookEventTransport implements EventTransport {
  private static final EventTransportCapabilities CAPABILITIES =
      new EventTransportCapabilities(
          true, true, false, "HMAC-signed webhook POST with 2xx receipts and public-only payload");

  @Override
  public EventTransportKind kind() {
    return EventTransportKind.WEBHOOK;
  }

  @Override
  public EventTransportCapabilities capabilities() {
    return CAPABILITIES;
  }
}
