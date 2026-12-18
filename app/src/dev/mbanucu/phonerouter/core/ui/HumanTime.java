package dev.mbanucu.phonerouter.core.ui;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

/** Formats event times as local clock time plus a short relative age. */
public final class HumanTime {
  private static final DateTimeFormatter SAME_DAY_CLOCK =
      DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
  private static final DateTimeFormatter OTHER_DAY_CLOCK =
      DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.ROOT);
  private static final long MILLIS_PER_MINUTE = 60_000L;
  private static final long MILLIS_PER_HOUR = 60L * MILLIS_PER_MINUTE;
  private static final long MILLIS_PER_DAY = 24L * MILLIS_PER_HOUR;
  private static final long MILLIS_PER_WEEK = 7L * MILLIS_PER_DAY;

  private HumanTime() {}

  public static String localWithRelative(long epochMillis, long now, ZoneId zone) {
    return clock(epochMillis, now, zone) + " (" + relative(epochMillis, now) + ")";
  }

  public static String clock(long epochMillis, long now, ZoneId zone) {
    requireEpoch(epochMillis, "epochMillis");
    requireEpoch(now, "now");
    ZoneId requiredZone = Objects.requireNonNull(zone, "zone");
    ZonedDateTime at = Instant.ofEpochMilli(epochMillis).atZone(requiredZone);
    ZonedDateTime reference = Instant.ofEpochMilli(now).atZone(requiredZone);
    return at.toLocalDate().equals(reference.toLocalDate())
        ? SAME_DAY_CLOCK.format(at)
        : OTHER_DAY_CLOCK.format(at);
  }

  public static String relative(long epochMillis, long now) {
    requireEpoch(epochMillis, "epochMillis");
    requireEpoch(now, "now");
    long elapsed = now - epochMillis;
    if (elapsed < 0) {
      return "in " + span(-elapsed);
    }
    if (elapsed < MILLIS_PER_MINUTE) {
      return "just now";
    }
    return span(elapsed) + " ago";
  }

  private static String span(long elapsedMillis) {
    if (elapsedMillis < MILLIS_PER_HOUR) {
      return Math.max(1L, elapsedMillis / MILLIS_PER_MINUTE) + "m";
    }
    if (elapsedMillis < MILLIS_PER_DAY) {
      return elapsedMillis / MILLIS_PER_HOUR + "h";
    }
    if (elapsedMillis < MILLIS_PER_WEEK) {
      return elapsedMillis / MILLIS_PER_DAY + "d";
    }
    return elapsedMillis / MILLIS_PER_WEEK + "w";
  }

  private static void requireEpoch(long value, String name) {
    if (value < 0) {
      throw new IllegalArgumentException(name + " must not be negative: " + value);
    }
  }
}
