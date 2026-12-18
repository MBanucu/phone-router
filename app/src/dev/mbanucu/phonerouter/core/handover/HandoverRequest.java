package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;

/** Request to start one endpoint handover against the current registry endpoint. */
public record HandoverRequest(
    String service,
    Endpoint replacement,
    HandoverReason reason,
    HandoverMode mode,
    long ackDeadline,
    long drainGraceMillis) {

  public HandoverRequest {
    HandoverValidation.requireText(service, "service");
    HandoverValidation.requirePresent(replacement, "replacement");
    if (!service.equals(replacement.service())) {
      throw new IllegalArgumentException(
          "replacement service must match handover service: " + service);
    }
    HandoverValidation.requirePresent(reason, "reason");
    HandoverValidation.requirePresent(mode, "mode");
    HandoverValidation.requireNotNegative(ackDeadline, "ackDeadline");
    HandoverValidation.requireNotNegative(drainGraceMillis, "drainGraceMillis");
  }
}
