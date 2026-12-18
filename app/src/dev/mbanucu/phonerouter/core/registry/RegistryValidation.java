package dev.mbanucu.phonerouter.core.registry;

import java.util.Optional;

/** Boundary checks shared by the registry data records and wire messages. */
public final class RegistryValidation {
  private static final int MAX_PORT = 65_535;

  private RegistryValidation() {}

  public static String requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
    return value;
  }

  public static String requirePublicPath(String value) {
    requireText(value, "publicPath");
    if (!value.startsWith("/") || value.length() < 2 || value.indexOf('/', 1) >= 0) {
      throw new IllegalArgumentException("publicPath must be one /<segment> path: " + value);
    }
    String segment = value.substring(1);
    if (segment.startsWith("_")) {
      throw new IllegalArgumentException("publicPath must not start an internal /_ path: " + value);
    }
    if (segment.chars().anyMatch(RegistryValidation::unsafePathCharacter)) {
      throw new IllegalArgumentException("publicPath contains unsafe characters: " + value);
    }
    return value;
  }

  public static String requireAddress(String value, String fieldName) {
    requireText(value, fieldName);
    rejectUnsafeCharacters(value, fieldName);
    if (value.contains("://")) {
      return requireSchemeAddress(value, fieldName);
    }
    return requireHostPort(value, fieldName);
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

  private static String requireSchemeAddress(String value, String fieldName) {
    String lower = value.toLowerCase();
    if (lower.startsWith("http://") || lower.startsWith("https://")) {
      int authorityStart = value.indexOf("://") + 3;
      requireAuthority(value.substring(authorityStart), fieldName, false, value);
      return value;
    }
    if (lower.startsWith("tcp://")) {
      int authorityStart = value.indexOf("://") + 3;
      requireAuthority(value.substring(authorityStart), fieldName, true, value);
      return value;
    }
    throw new IllegalArgumentException(
        fieldName + " must be http(s)://host[:port], tcp://host:port or host:port: " + value);
  }

  private static String requireHostPort(String value, String fieldName) {
    requireAuthority(value, fieldName, true, value);
    return value;
  }

  private static void requireAuthority(
      String authority, String fieldName, boolean portRequired, String original) {
    if (authority.isEmpty()
        || authority.contains("/")
        || authority.contains("?")
        || authority.contains("#")
        || authority.contains("@")
        || authority.contains("\\")) {
      throw new IllegalArgumentException(
          fieldName + " must be http(s)://host[:port], tcp://host:port or host:port: " + original);
    }
    HostPort hostPort = split(authority, fieldName, original);
    validateHost(hostPort.host(), fieldName, original);
    if (portRequired || hostPort.port().isPresent()) {
      if (hostPort.port().isEmpty()) {
        throw new IllegalArgumentException(fieldName + " requires host:port: " + original);
      }
      validatePort(hostPort.port().get(), fieldName, original);
    }
  }

  private static void validateHost(String host, String fieldName, String original) {
    if (host.isEmpty()) {
      throw new IllegalArgumentException(fieldName + " has an empty host: " + original);
    }
    boolean ipv6 = host.startsWith("[") && host.endsWith("]");
    if (ipv6) {
      String inner = host.substring(1, host.length() - 1);
      if (inner.isEmpty()
          || inner
              .chars()
              .anyMatch(character ->
                  !(Character.digit(character, 16) >= 0 || character == ':' || character == '.'))) {
        throw new IllegalArgumentException(fieldName + " has an invalid host: " + original);
      }
      return;
    }
    for (int index = 0; index < host.length(); index++) {
      char character = host.charAt(index);
      boolean allowed =
          Character.isLetterOrDigit(character)
              || character == '.'
              || character == '-'
              || character == '_';
      if (!allowed) {
        throw new IllegalArgumentException(fieldName + " has an invalid host: " + original);
      }
    }
    if (host.startsWith("-") || host.endsWith("-") || host.contains("..")) {
      throw new IllegalArgumentException(fieldName + " has an invalid host: " + original);
    }
  }

  private static void validatePort(String port, String fieldName, String original) {
    if (port.isEmpty() || !port.chars().allMatch(Character::isDigit)) {
      throw new IllegalArgumentException(fieldName + " has an invalid port: " + original);
    }
    int value;
    try {
      value = Integer.parseInt(port);
    } catch (NumberFormatException error) {
      throw new IllegalArgumentException(fieldName + " has an invalid port: " + original, error);
    }
    if (value < 1 || value > MAX_PORT) {
      throw new IllegalArgumentException(fieldName + " has an invalid port: " + original);
    }
  }

  private static HostPort split(String authority, String fieldName, String original) {
    if (authority.startsWith("[")) {
      int end = authority.indexOf(']');
      if (end < 0) {
        throw new IllegalArgumentException(fieldName + " has an invalid host: " + original);
      }
      String host = authority.substring(0, end + 1);
      String remainder = authority.substring(end + 1);
      if (remainder.isEmpty()) {
        return new HostPort(host, Optional.empty());
      }
      if (!remainder.startsWith(":") || remainder.indexOf(':', 1) >= 0) {
        throw new IllegalArgumentException(fieldName + " has an invalid host: " + original);
      }
      return new HostPort(host, Optional.of(remainder.substring(1)));
    }
    int colon = authority.indexOf(':');
    if (colon < 0) {
      return new HostPort(authority, Optional.empty());
    }
    if (authority.indexOf(':', colon + 1) >= 0) {
      throw new IllegalArgumentException(fieldName + " has an invalid host: " + original);
    }
    return new HostPort(authority.substring(0, colon), Optional.of(authority.substring(colon + 1)));
  }

  private static void rejectUnsafeCharacters(String value, String fieldName) {
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character <= 0x20 || character == 0x7f) {
        throw new IllegalArgumentException(
            fieldName + " must not contain whitespace or control characters");
      }
    }
  }

  private static boolean unsafePathCharacter(int character) {
    return character <= 0x20
        || character == 0x7f
        || character == '?'
        || character == '#'
        || character == '\\';
  }

  private record HostPort(String host, Optional<String> port) {}
}
