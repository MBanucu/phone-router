package dev.mbanucu.phonerouter.core.events;

/** Production registration of the four existing event transports behind the EventTransport SPI. */
public final class BuiltInEventTransports {
  private BuiltInEventTransports() {}

  public static EventTransportRegistry registry() {
    EventTransportRegistry registry = new EventTransportRegistry();
    registry.register(new WssEventTransport());
    registry.register(new SseEventTransport());
    registry.register(new WebhookEventTransport());
    registry.register(new PullEventTransport());
    return registry;
  }
}
