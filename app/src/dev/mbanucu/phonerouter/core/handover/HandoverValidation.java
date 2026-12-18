package dev.mbanucu.phonerouter.core.handover;

/** Boundary checks shared by the handover state machine records. */
final class HandoverValidation {
  private HandoverValidation() {}

  static String requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
    return value;
  }

  static <T> T requirePresent(T value, String fieldName) {
    if (value == null) {
      throw new IllegalArgumentException(fieldName + " must not be null");
    }
    return value;
  }

  static void requireNotNegative(long value, String fieldName) {
    if (value < 0) {
      throw new IllegalArgumentException(fieldName + " must not be negative: " + value);
    }
  }
}
