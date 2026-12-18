package dev.mbanucu.phonerouter.core.handover;

import java.util.List;

/** Decision to retire the old endpoint, with the subscribers that never acknowledged. */
public record HandoverRetirement(
    String handoverId,
    String service,
    long oldGeneration,
    long newGeneration,
    HandoverReason reason,
    long retiredAt,
    List<String> missingSubscribers,
    List<Acknowledgement> acknowledgements) {

  public HandoverRetirement {
    HandoverValidation.requireText(handoverId, "handoverId");
    HandoverValidation.requireText(service, "service");
    HandoverValidation.requirePresent(reason, "reason");
    HandoverValidation.requireNotNegative(retiredAt, "retiredAt");
    HandoverValidation.requirePresent(missingSubscribers, "missingSubscribers");
    HandoverValidation.requirePresent(acknowledgements, "acknowledgements");
    for (String missing : missingSubscribers) {
      HandoverValidation.requireText(missing, "missingSubscriber");
    }
    for (Acknowledgement acknowledgement : acknowledgements) {
      HandoverValidation.requirePresent(acknowledgement, "acknowledgement");
    }
    missingSubscribers = List.copyOf(missingSubscribers);
    acknowledgements = List.copyOf(acknowledgements);
  }

  public int activeSessionsOnOld() {
    return acknowledgements.stream().mapToInt(Acknowledgement::activeSessionsOnOld).sum();
  }
}
