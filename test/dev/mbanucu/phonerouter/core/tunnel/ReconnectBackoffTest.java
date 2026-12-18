package dev.mbanucu.phonerouter.core.tunnel;

import java.time.Duration;

/** JVM tests for capped exponential reconnect backoff with jitter. */
public final class ReconnectBackoffTest {
  public static void main(String[] args) {
    defaultScheduleDoublesWithJitterAndCapsAtMax();
    clampsRandomInputAndNormalizesAttempts();
    rejectsInvalidPolicy();
    System.out.println("PASS ReconnectBackoffTest");
  }

  private static void defaultScheduleDoublesWithJitterAndCapsAtMax() {
    ReconnectBackoff backoff = ReconnectBackoff.defaults();

    assertEquals(500L, backoff.delayMillis(1, 0.0));
    assertEquals(1_000L, backoff.delayMillis(1, 1.0));
    assertEquals(1_500L, backoff.delayMillis(2, 0.5));
    assertEquals(4_000L, backoff.delayMillis(3, 1.0));
    assertEquals(4_000L, backoff.delayMillis(5, 0.0));
    assertEquals(8_000L, backoff.delayMillis(5, 1.0));
    assertEquals(30_000L, backoff.delayMillis(100, 1.0));
    assertEquals(15_000L, backoff.delayMillis(100, 0.0));
  }

  private static void clampsRandomInputAndNormalizesAttempts() {
    ReconnectBackoff backoff =
        new ReconnectBackoff(Duration.ofMillis(200), Duration.ofMillis(3_000), 3.0, 0.5);

    assertEquals(100L, backoff.delayMillis(0, 0.0));
    assertEquals(200L, backoff.delayMillis(1, 1.0));
    assertEquals(300L, backoff.delayMillis(2, 0.0));
    assertEquals(600L, backoff.delayMillis(2, 1.0));
    assertEquals(3_000L, backoff.delayMillis(50, 1.0));
    assertEquals(1_500L, backoff.delayMillis(50, 0.0));
    assertEquals(1_500L, backoff.delayMillis(1, -1.0));
    assertEquals(200L, backoff.delayMillis(1, 2.0));
    assertEquals(1_500L, backoff.delayMillis(1, Double.NaN));
  }

  private static void rejectsInvalidPolicy() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new ReconnectBackoff(Duration.ZERO, Duration.ofSeconds(1), 2.0, 0.5));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ReconnectBackoff(
                Duration.ofMillis(500), Duration.ofMillis(100), 2.0, 0.5));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ReconnectBackoff(
                Duration.ofMillis(100), Duration.ofMillis(500), 0.5, 0.5));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ReconnectBackoff(
                Duration.ofMillis(100), Duration.ofMillis(500), 2.0, -0.1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ReconnectBackoff(
                Duration.ofMillis(100), Duration.ofMillis(500), 2.0, 1.1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ReconnectBackoff(
                Duration.ofMillis(100), Duration.ofMillis(500), Double.NaN, 0.5));
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(long expected, long actual) {
    if (expected != actual) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
