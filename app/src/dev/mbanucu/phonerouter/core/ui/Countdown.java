package dev.mbanucu.phonerouter.core.ui;

/** Compact remaining-time labels shared by route list and detail screens. */
public final class Countdown {
  private static final long MILLIS_PER_SECOND = 1_000L;
  private static final long SECONDS_PER_MINUTE = 60L;
  private static final long SECONDS_PER_HOUR = 3_600L;

  private Countdown() {}

  public static String remaining(long expiresAt, long now) {
    long remainingMillis = expiresAt - now;
    if (remainingMillis <= 0) {
      return "expired";
    }
    long totalSeconds = (remainingMillis + MILLIS_PER_SECOND - 1L) / MILLIS_PER_SECOND;
    long hours = totalSeconds / SECONDS_PER_HOUR;
    long minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE;
    long seconds = totalSeconds % SECONDS_PER_MINUTE;
    if (hours > 0) {
      return hours + "h " + minutes + "m " + seconds + "s";
    }
    if (minutes > 0) {
      return minutes + "m " + seconds + "s";
    }
    return seconds + "s";
  }
}
