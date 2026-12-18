package dev.mbanucu.phonerouter.core.handover;

/** One subscriber known to the phone with its connection state at handover start. */
public record HandoverSubscriber(String id, SubscriberKind kind, SubscriberPresence presence) {

  public HandoverSubscriber {
    HandoverValidation.requireText(id, "id");
    HandoverValidation.requirePresent(kind, "kind");
    HandoverValidation.requirePresent(presence, "presence");
  }
}
