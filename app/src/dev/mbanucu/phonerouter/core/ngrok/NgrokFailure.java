package dev.mbanucu.phonerouter.core.ngrok;

import java.util.regex.Pattern;

/** Formats bounded, single-line quota failure text with tokens and control characters removed. */
public final class NgrokFailure {
  private static final int MAX_LENGTH = 240;
  private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+");
  private static final Pattern NGROK_TOKEN = Pattern.compile("\\bngrok_[A-Za-z0-9_]{8,}\\b");
  private static final Pattern LONG_TOKEN = Pattern.compile("\\b[A-Za-z0-9_-]{32,}\\b");
  private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}]+");

  private NgrokFailure() {}

  public static String detail(Throwable failure) {
    String message = failure == null ? "" : failure.getMessage();
    if (message == null || message.isBlank()) {
      return failure == null ? "unknown error" : failure.getClass().getSimpleName();
    }
    return sanitize(message);
  }

  static String detail(String raw, String token) {
    String value = raw == null ? "" : raw;
    if (token != null && !token.isEmpty()) {
      value = value.replace(token, "[redacted]");
    }
    return sanitize(value);
  }

  static String sanitize(String raw) {
    String cleaned = raw == null ? "" : raw;
    cleaned = BEARER.matcher(cleaned).replaceAll("[redacted]");
    cleaned = NGROK_TOKEN.matcher(cleaned).replaceAll("[redacted]");
    cleaned = LONG_TOKEN.matcher(cleaned).replaceAll("[redacted]");
    cleaned = CONTROL.matcher(cleaned).replaceAll(" ").strip();
    if (cleaned.length() > MAX_LENGTH) {
      cleaned = cleaned.substring(0, MAX_LENGTH - 3).stripTrailing() + "...";
    }
    return cleaned;
  }

  static String requireMessage(String raw) {
    String sanitized = sanitize(raw);
    return sanitized.isEmpty() ? "ngrok quota error" : sanitized;
  }
}
