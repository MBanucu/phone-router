package dev.mbanucu.phonerouter.core.graph;

/** Boundary checks shared by the directory network graph model records. */
final class GraphValidation {
  private GraphValidation() {}

  static <T> T require(T value, String fieldName) {
    if (value == null) {
      throw new IllegalArgumentException(fieldName + " must not be null");
    }
    return value;
  }
}
