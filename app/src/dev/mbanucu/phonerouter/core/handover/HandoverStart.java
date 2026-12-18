package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Opening facts for one endpoint handover. */
public record HandoverStart(
    String handoverId,
    String service,
    long oldGeneration,
    long newGeneration,
    HandoverReason reason,
    HandoverMode mode,
    long startedAt,
    long ackDeadline,
    long drainGraceMillis,
    List<HandoverSubscriber> subscribers) {

  public HandoverStart {
    HandoverValidation.requireText(handoverId, "handoverId");
    HandoverValidation.requireText(service, "service");
    if (oldGeneration < 1) {
      throw new IllegalArgumentException("oldGeneration must be at least 1: " + oldGeneration);
    }
    if (newGeneration <= oldGeneration) {
      throw new IllegalArgumentException(
          "newGeneration must be after oldGeneration: " + newGeneration);
    }
    HandoverValidation.requirePresent(reason, "reason");
    HandoverValidation.requirePresent(mode, "mode");
    HandoverValidation.requireNotNegative(startedAt, "startedAt");
    if (ackDeadline <= startedAt) {
      throw new IllegalArgumentException("ackDeadline must be after startedAt: " + ackDeadline);
    }
    HandoverValidation.requireNotNegative(drainGraceMillis, "drainGraceMillis");
    HandoverValidation.requirePresent(subscribers, "subscribers");
    Set<String> seen = new HashSet<>();
    for (HandoverSubscriber subscriber : subscribers) {
      HandoverValidation.requirePresent(subscriber, "subscriber");
      if (!seen.add(subscriber.id())) {
        throw new IllegalArgumentException("subscriber must be unique: " + subscriber.id());
      }
    }
    subscribers = List.copyOf(subscribers);
  }
}
