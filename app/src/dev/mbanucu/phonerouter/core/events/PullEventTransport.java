package dev.mbanucu.phonerouter.core.events;

/** Built-in pull transport plugin wrapping /_resolve lookups and replay cursor reads. */
public final class PullEventTransport implements EventTransport {
  private static final EventTransportCapabilities CAPABILITIES =
      new EventTransportCapabilities(
          false, false, false, "on-demand pull via /_resolve and replay cursor");

  @Override
  public EventTransportKind kind() {
    return EventTransportKind.PULL;
  }

  @Override
  public EventTransportCapabilities capabilities() {
    return CAPABILITIES;
  }
}
