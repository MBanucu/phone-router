package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.handover.SubscriberKind;

/**
 * Capability descriptor of one event transport: live push, delivery receipts, whether receipts feed
 * the handover ACK set, and a short description.
 */
public record EventTransportCapabilities(
    boolean push, boolean deliveryReceipts, boolean ackCapable, String description) {

  public EventTransportCapabilities {
    if (ackCapable && !deliveryReceipts) {
      throw new IllegalArgumentException("ackCapable requires deliveryReceipts");
    }
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description must not be blank");
    }
    description = description.strip();
  }

  /** Handover subscriber kind this transport reports for its subscribers. */
  public SubscriberKind subscriberKind() {
    return ackCapable ? SubscriberKind.ACK_CAPABLE : SubscriberKind.PULL_ONLY;
  }
}
