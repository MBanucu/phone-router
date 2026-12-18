package dev.mbanucu.phonerouter.core.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** JVM tests for in-memory browser session storage. */
public final class SessionStoreTest {
  public static void main(String[] args) {
    createIssuesUniqueValidSessions();
    unknownTokenIsRejected();
    blankOrNullTokenIsRejected();
    expiredSessionIsRejected();
    constructorRejectsNonPositiveLifetime();
    System.out.println("PASS SessionStoreTest");
  }

  private static void createIssuesUniqueValidSessions() {
    SessionStore store = new SessionStore();

    String first = store.create();
    String second = store.create();

    assertTrue(!first.isBlank() && !second.isBlank());
    assertTrue(!first.equals(second));
    assertTrue(store.isValid(first));
    assertTrue(store.isValid(second));
  }

  private static void unknownTokenIsRejected() {
    SessionStore store = new SessionStore();

    assertTrue(!store.isValid("unknown-session-token"));
  }

  private static void blankOrNullTokenIsRejected() {
    SessionStore store = new SessionStore();

    assertTrue(!store.isValid(""));
    assertTrue(!store.isValid("   "));
    assertTrue(!store.isValid(null));
  }

  private static void expiredSessionIsRejected() {
    MutableClock clock = new MutableClock(1_000_000L);
    SessionStore store = new SessionStore(Duration.ofMinutes(10), clock);
    String session = store.create();

    clock.advance(Duration.ofMinutes(11));

    assertTrue(!store.isValid(session));
  }

  private static void constructorRejectsNonPositiveLifetime() {
    MutableClock clock = new MutableClock(1_000_000L);

    assertThrows(IllegalArgumentException.class, () -> new SessionStore(Duration.ZERO, clock));
    assertThrows(
        IllegalArgumentException.class, () -> new SessionStore(Duration.ofSeconds(-1), clock));
  }

  private static void assertTrue(boolean condition) {
    if (!condition) {
      throw new AssertionError("expected true");
    }
  }

  private static void assertThrows(Class<? extends Throwable> expected, Runnable action) {
    try {
      action.run();
    } catch (Throwable error) {
      if (expected.isInstance(error)) {
        return;
      }
      throw new AssertionError(
          "expected " + expected.getSimpleName() + " but was " + error.getClass().getSimpleName());
    }
    throw new AssertionError("expected " + expected.getSimpleName());
  }

  private static final class MutableClock extends Clock {
    private long millis;

    MutableClock(long millis) {
      this.millis = millis;
    }

    void advance(Duration duration) {
      millis += duration.toMillis();
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis);
    }
  }
}
