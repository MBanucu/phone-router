package dev.mbanucu.phonerouter.core.events;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for short-lived single-use SSE tickets. */
public final class SseTicketStoreTest {
  public static void main(String[] args) throws Exception {
    ticketIsUniqueAndCarriesExpiry();
    ticketRedeemsOnlyOnce();
    expiredTicketIsRejected();
    unknownTicketIsRejected();
    blankBearerTokenIsRejected();
    System.out.println("PASS SseTicketStoreTest");
  }

  private static void ticketIsUniqueAndCarriesExpiry() {
    Clock clock = new Clock(1_000L);
    SseTicketStore store = new SseTicketStore(60_000L, clock);
    SseTicketStore.IssuedTicket first = store.issue("token-a");
    SseTicketStore.IssuedTicket second = store.issue("token-a");

    assertTrue(!first.ticket().isBlank(), "ticket must not be blank");
    assertTrue(!first.ticket().equals(second.ticket()), "tickets must be unique");
    assertEquals(61_000L, first.expiresAt());
  }

  private static void ticketRedeemsOnlyOnce() {
    Clock clock = new Clock(1_000L);
    SseTicketStore store = new SseTicketStore(60_000L, clock);
    String ticket = store.issue("token-a").ticket();

    assertEquals(Optional.of("token-a"), store.redeem(ticket));
    assertTrue(store.redeem(ticket).isEmpty(), "second redeem must fail");
  }

  private static void expiredTicketIsRejected() {
    Clock clock = new Clock(1_000L);
    SseTicketStore store = new SseTicketStore(60_000L, clock);
    String ticket = store.issue("token-a").ticket();
    clock.set(61_000L);

    assertTrue(store.redeem(ticket).isEmpty(), "expired ticket must be rejected");
  }

  private static void unknownTicketIsRejected() {
    SseTicketStore store = new SseTicketStore(60_000L, () -> 1_000L);
    assertTrue(store.redeem("missing").isEmpty(), "unknown ticket must be rejected");
    assertTrue(store.redeem(null).isEmpty(), "null ticket must be rejected");
  }

  private static void blankBearerTokenIsRejected() {
    SseTicketStore store = new SseTicketStore(60_000L, () -> 1_000L);
    try {
      store.issue(" ");
      throw new AssertionError("blank bearer token must be rejected");
    } catch (IllegalArgumentException expected) {
      // Expected: a ticket must be bound to an authenticated token.
    }
  }

  private static final class Clock implements java.util.function.LongSupplier {
    private final AtomicLong now;

    Clock(long start) {
      this.now = new AtomicLong(start);
    }

    void set(long value) {
      now.set(value);
    }

    @Override
    public long getAsLong() {
      return now.get();
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
