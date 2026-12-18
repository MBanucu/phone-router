package dev.mbanucu.phonerouter.core.registry;

/** Boundary checks shared by the registry data records. */
final class RegistryValidation {
  private RegistryValidation() {}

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

  static long requireNonNegative(long value, String fieldName) {
    if (value < 0) {
      throw new IllegalArgumentException(fieldName + " must not be negative: " + value);
    }
    return value;
  }
}
