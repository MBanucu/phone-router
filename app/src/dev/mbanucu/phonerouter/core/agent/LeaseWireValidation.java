package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.RegistryValidation;

/** Shared fail-closed validation for on-demand lease wire strings. */
final class LeaseWireValidation {
  static final int MAX_IDENTIFIER_BYTES = 256;
  static final int MAX_SERVICE_BYTES = 253;
  static final int MAX_CODE_BYTES = 64;
  static final int MAX_REASON_BYTES = 256;

  private LeaseWireValidation() {}

  static String requireRequestId(String value) {
    if (value == null || value.isBlank() || value.length() > MAX_IDENTIFIER_BYTES) {
      throw new IllegalArgumentException(
          "requestId must be 1.." + MAX_IDENTIFIER_BYTES + " characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character <= 0x20 || character >= 0x7f) {
        throw new IllegalArgumentException(
            "requestId must be printable ASCII without whitespace or control characters");
      }
    }
    return value;
  }

  static String requireMessageText(String value, String fieldName, int maxLength) {
    if (value == null || value.isBlank() || value.length() > maxLength) {
      throw new IllegalArgumentException(fieldName + " must be 1.." + maxLength + " characters");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x20 || character >= 0x7f) {
        throw new IllegalArgumentException(fieldName + " must not contain control characters");
      }
    }
    return value;
  }

  static String requireService(String value) {
    return RegistryValidation.requireHostname(value, "service");
  }
}
