package dev.mbanucu.phonerouter.core.events;

import java.util.List;
import java.util.Objects;

/** Handover metadata carried by endpoint events so subscribers know the barrier and retirement. */
public record HandoverNotice(
    String handoverId,
    String reason,
    boolean ackRequired,
    long ackDeadline,
    List<String> missingSubscribers) {

  public HandoverNotice(String handoverId, String reason, boolean ackRequired, long ackDeadline) {
    this(handoverId, reason, ackRequired, ackDeadline, List.of());
  }

  public HandoverNotice {
    requireText(handoverId, "handoverId");
    requireText(reason, "reason");
    if (ackDeadline < 0) {
      throw new IllegalArgumentException("ackDeadline must not be negative: " + ackDeadline);
    }
    Objects.requireNonNull(missingSubscribers, "missingSubscribers");
    for (String missing : missingSubscribers) {
      requireText(missing, "missingSubscriber");
    }
    missingSubscribers = List.copyOf(missingSubscribers);
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
