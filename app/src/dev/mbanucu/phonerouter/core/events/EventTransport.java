package dev.mbanucu.phonerouter.core.events;

import java.util.Optional;

/**
 * One event delivery plugin behind the event-transport SPI. Subscriptions select transports by kind
 * through {@link EventTransportRegistry} and never name a concrete transport class.
 */
public interface EventTransport {
  EventTransportKind kind();

  EventTransportCapabilities capabilities();

  /**
   * Returns why this transport cannot serve a subscription with these requirements, or empty when
   * viable. An exception thrown here is treated as a rejection by the selector.
   */
  default Optional<String> rejection(EventTransportRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    if (request.requireDeliveryReceipts() && !capabilities().deliveryReceipts()) {
      return Optional.of("no delivery receipts");
    }
    return Optional.empty();
  }
}
