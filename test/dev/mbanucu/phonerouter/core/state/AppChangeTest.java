package dev.mbanucu.phonerouter.core.state;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** JVM tests for the humanized Status recent-event line. */
public final class AppChangeTest {
  private static final long NOW = Instant.parse("2026-12-18T20:11:00Z").toEpochMilli();

  public static void main(String[] args) {
    rendersLocalClockAndRelativeAgeInConfiguredZone();
    rejectsNullZoneAndNegativeClock();
    System.out.println("PASS AppChangeTest");
  }

  private static void rendersLocalClockAndRelativeAgeInConfiguredZone() {
    AppChange change =
        new AppChange(
            1,
            NOW - 120_000L,
            ChangeActor.ADB,
            AppScreen.STATUS,
            "start",
            "directory started");
    assertEquals(
        "20:09 (2m ago) | adb | start | directory started",
        change.renderLine(NOW, ZoneOffset.UTC));
    assertEquals(
        "05:09 (2m ago) | adb | start | directory started",
        change.renderLine(NOW, ZoneId.of("Asia/Tokyo")));
    if (change.renderLine().contains("2026-")) {
      throw new AssertionError("default renderLine must not use raw ISO timestamps");
    }
  }

  private static void rejectsNullZoneAndNegativeClock() {
    AppChange change =
        new AppChange(
            1, NOW, ChangeActor.SYSTEM, AppScreen.STATUS, "start", "directory started");
    try {
      change.renderLine(NOW, null);
      throw new AssertionError("expected NullPointerException");
    } catch (NullPointerException expected) {
      // expected
    }
    try {
      change.renderLine(-1L, ZoneOffset.UTC);
      throw new AssertionError("expected IllegalArgumentException");
    } catch (IllegalArgumentException expected) {
      // expected
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
