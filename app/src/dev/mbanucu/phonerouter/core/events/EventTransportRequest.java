package dev.mbanucu.phonerouter.core.events;

/** Per-subscription requirements selection checks against transport capabilities. */
public record EventTransportRequest(boolean requireDeliveryReceipts) {
  public static EventTransportRequest standard() {
    return new EventTransportRequest(false);
  }

  public static EventTransportRequest requiringReceipts() {
    return new EventTransportRequest(true);
  }
}
