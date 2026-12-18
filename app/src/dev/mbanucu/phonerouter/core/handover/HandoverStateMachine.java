package dev.mbanucu.phonerouter.core.handover;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Pure ACK-barrier state machine for one endpoint handover; time is supplied by the caller. */
public final class HandoverStateMachine {
  private final HandoverStart start;
  private final Set<String> requiredSubscribers;
  private final Map<String, Acknowledgement> acknowledgements = new LinkedHashMap<>();
  private final boolean barrierSkipped;

  public HandoverStateMachine(HandoverStart start) {
    this.start = HandoverValidation.requirePresent(start, "start");
    this.requiredSubscribers = snapshotRequired(start.subscribers());
    this.barrierSkipped =
        start.reason() == HandoverReason.LEAK || start.reason() == HandoverReason.REVOKE;
  }

  public Set<String> requiredSubscribers() {
    return Collections.unmodifiableSet(requiredSubscribers);
  }

  public List<Acknowledgement> acknowledgements() {
    return List.copyOf(acknowledgements.values());
  }

  public HandoverState state(long now) {
    requireNotBeforeStart(now);
    if (barrierSkipped) {
      return HandoverState.RETIRED;
    }
    if (acknowledgements.keySet().containsAll(requiredSubscribers)) {
      return now >= retirementTime() ? HandoverState.RETIRED : HandoverState.DRAINING;
    }
    return now >= start.ackDeadline() ? HandoverState.RETIRED : HandoverState.AWAITING_ACKS;
  }

  public AckOutcome acknowledge(String subscriberId, int activeSessionsOnOld, long now) {
    HandoverValidation.requireText(subscriberId, "subscriberId");
    if (activeSessionsOnOld < 0) {
      throw new IllegalArgumentException(
          "activeSessionsOnOld must not be negative: " + activeSessionsOnOld);
    }
    requireNotBeforeStart(now);
    if (!requiredSubscribers.contains(subscriberId)) {
      return AckOutcome.NOT_REQUIRED;
    }
    if (acknowledgements.containsKey(subscriberId)) {
      return AckOutcome.DUPLICATE;
    }
    if (state(now) == HandoverState.RETIRED) {
      return AckOutcome.RETIRED;
    }
    acknowledgements.put(subscriberId, new Acknowledgement(subscriberId, activeSessionsOnOld, now));
    return AckOutcome.RECORDED;
  }

  public void subscriberJoined(String subscriberId, SubscriberKind kind, long now) {
    HandoverValidation.requireText(subscriberId, "subscriberId");
    HandoverValidation.requirePresent(kind, "kind");
    requireNotBeforeStart(now);
    // Mid-handover joiners get the new snapshot and never join the required set.
  }

  public Optional<HandoverRetirement> retirement(long now) {
    requireNotBeforeStart(now);
    if (state(now) != HandoverState.RETIRED) {
      return Optional.empty();
    }
    return Optional.of(
        new HandoverRetirement(
            start.handoverId(),
            start.service(),
            start.oldGeneration(),
            start.newGeneration(),
            start.reason(),
            retirementTime(),
            missingSubscribers(),
            acknowledgements()));
  }

  private long retirementTime() {
    if (barrierSkipped) {
      return start.startedAt();
    }
    if (acknowledgements.keySet().containsAll(requiredSubscribers)) {
      long lastAckAt =
          acknowledgements.values().stream()
              .mapToLong(Acknowledgement::acknowledgedAt)
              .max()
              .orElse(start.startedAt());
      return Math.min(lastAckAt + start.drainGraceMillis(), start.ackDeadline());
    }
    return start.ackDeadline();
  }

  private List<String> missingSubscribers() {
    return requiredSubscribers.stream()
        .filter(subscriber -> !acknowledgements.containsKey(subscriber))
        .toList();
  }

  private void requireNotBeforeStart(long now) {
    if (now < start.startedAt()) {
      throw new IllegalArgumentException("now must not be before startedAt: " + now);
    }
  }

  private static Set<String> snapshotRequired(List<HandoverSubscriber> subscribers) {
    Set<String> required = new LinkedHashSet<>();
    for (HandoverSubscriber subscriber : subscribers) {
      if (subscriber.kind() == SubscriberKind.ACK_CAPABLE
          && subscriber.presence() == SubscriberPresence.CONNECTED) {
        required.add(subscriber.id());
      }
    }
    return required;
  }
}
