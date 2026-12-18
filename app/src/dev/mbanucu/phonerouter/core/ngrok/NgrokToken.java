package dev.mbanucu.phonerouter.core.ngrok;

/** Validation for the ngrok scoped access token before app-private storage or HTTP use. */
public final class NgrokToken {
  public static final int MAX_LENGTH = 4096;

  private NgrokToken() {}

  /** Trims surrounding whitespace/newlines and rejects blank, whitespace, control or huge input. */
  public static String normalize(String raw) {
    if (raw == null) {
      throw new IllegalArgumentException("ngrok token must not be null");
    }
    String candidate = raw.strip();
    if (candidate.isEmpty()) {
      throw new IllegalArgumentException("ngrok token must not be blank");
    }
    if (candidate.length() > MAX_LENGTH) {
      throw new IllegalArgumentException("ngrok token is too long");
    }
    for (int index = 0; index < candidate.length(); index++) {
      char current = candidate.charAt(index);
      if (current <= 0x20 || current >= 0x7f) {
        throw new IllegalArgumentException("ngrok token contains whitespace or control characters");
      }
    }
    return candidate;
  }
}
