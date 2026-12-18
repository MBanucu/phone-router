package dev.mbanucu.phonerouter.core.handover;

/** One required subscriber's ACK that it applied the new endpoint. */
public record Acknowledgement(String subscriberId, int activeSessionsOnOld, long acknowledgedAt) {

  public Acknowledgement {
    HandoverValidation.requireText(subscriberId, "subscriberId");
    if (activeSessionsOnOld < 0) {
      throw new IllegalArgumentException(
          "activeSessionsOnOld must not be negative: " + activeSessionsOnOld);
    }
    HandoverValidation.requireNotNegative(acknowledgedAt, "acknowledgedAt");
  }
}
