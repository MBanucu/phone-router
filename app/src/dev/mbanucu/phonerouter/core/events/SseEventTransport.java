package dev.mbanucu.phonerouter.core.events;

/** Built-in Server-Sent Events transport plugin wrapping /_events/sse and its ticket endpoint. */
public final class SseEventTransport implements EventTransport {
  private static final EventTransportCapabilities CAPABILITIES =
      new EventTransportCapabilities(
          true, false, false, "read-only SSE /_events/sse stream behind short-lived ticket");

  @Override
  public EventTransportKind kind() {
    return EventTransportKind.SSE;
  }

  @Override
  public EventTransportCapabilities capabilities() {
    return CAPABILITIES;
  }
}
