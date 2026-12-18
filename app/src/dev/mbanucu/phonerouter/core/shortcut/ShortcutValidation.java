package dev.mbanucu.phonerouter.core.shortcut;

/** Boundary checks shared by the shortcut candidate sources and publisher. */
final class ShortcutValidation {
  private ShortcutValidation() {}

  static String requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
    return value.strip();
  }

  static String requireService(String value) {
    String service = requireText(value, "service");
    if (service.contains("/")) {
      throw new IllegalArgumentException("service must be one path segment: " + service);
    }
    return service;
  }

  static long requirePositive(long value, String fieldName) {
    if (value <= 0) {
      throw new IllegalArgumentException(fieldName + " must be positive: " + value);
    }
    return value;
  }

  static long requireNonNegative(long value, String fieldName) {
    if (value < 0) {
      throw new IllegalArgumentException(fieldName + " must not be negative: " + value);
    }
    return value;
  }

  static int requirePort(int port) {
    if (port < 1 || port > 65_535) {
      throw new IllegalArgumentException("port must be 1..65535: " + port);
    }
    return port;
  }

  static CandidateRequest requireRequest(CandidateRequest request) {
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    return request;
  }

  static String hostPort(String host, int port) {
    String cleanHost = requireText(host, "host");
    if (cleanHost.chars().anyMatch(Character::isWhitespace) || cleanHost.contains("/")) {
      throw new IllegalArgumentException("host must be a bare host name or address: " + host);
    }
    requirePort(port);
    if (cleanHost.contains(":") && !cleanHost.startsWith("[")) {
      return "[" + cleanHost + "]:" + port;
    }
    return cleanHost + ":" + port;
  }
}
