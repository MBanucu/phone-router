package dev.mbanucu.phonerouter.core.ui;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** JVM tests for local clock plus relative age formatting used on Status. */
public final class HumanTimeTest {
  private static final long NOW = Instant.parse("2026-12-18T20:11:00Z").toEpochMilli();

  public static void main(String[] args) {
    formatsSameDayLocalClockAndRelativeAge();
    includesDateWhenNotSameLocalDay();
    formatsRelativeSpansAndFutureTimes();
    rejectsMalformedInput();
    System.out.println("PASS HumanTimeTest");
  }

  private static void formatsSameDayLocalClockAndRelativeAge() {
    assertEquals(
        "20:09 (2m ago)", HumanTime.localWithRelative(NOW - 120_000L, NOW, ZoneOffset.UTC));
    assertEquals("20:11 (just now)", HumanTime.localWithRelative(NOW, NOW, ZoneOffset.UTC));
    assertEquals("20:09 (1m ago)", HumanTime.localWithRelative(NOW - 61_000L, NOW, ZoneOffset.UTC));
  }

  private static void includesDateWhenNotSameLocalDay() {
    long previousDay = NOW - 26L * 60L * 60L * 1_000L;
    assertEquals(
        "Dec 17 18:11 (1d ago)", HumanTime.localWithRelative(previousDay, NOW, ZoneOffset.UTC));
    assertEquals(
        "05:09 (2m ago)",
        HumanTime.localWithRelative(NOW - 120_000L, NOW, ZoneId.of("Asia/Tokyo")));
  }

  private static void formatsRelativeSpansAndFutureTimes() {
    assertEquals("just now", HumanTime.relative(NOW - 59_000L, NOW));
    assertEquals("1m ago", HumanTime.relative(NOW - 60_000L, NOW));
    assertEquals("2h ago", HumanTime.relative(NOW - 2L * 60L * 60L * 1_000L, NOW));
    assertEquals("3d ago", HumanTime.relative(NOW - 3L * 24L * 60L * 60L * 1_000L, NOW));
    assertEquals("2w ago", HumanTime.relative(NOW - 14L * 24L * 60L * 60L * 1_000L, NOW));
    assertEquals("in 5m", HumanTime.relative(NOW + 5L * 60L * 1_000L, NOW));
  }

  private static void rejectsMalformedInput() {
    assertThrows(NullPointerException.class, () -> HumanTime.localWithRelative(NOW, NOW, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> HumanTime.localWithRelative(-1L, NOW, ZoneOffset.UTC));
    assertThrows(
        IllegalArgumentException.class,
        () -> HumanTime.localWithRelative(NOW, -1L, ZoneOffset.UTC));
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
