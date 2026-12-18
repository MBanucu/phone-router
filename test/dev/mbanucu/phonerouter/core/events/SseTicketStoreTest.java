package dev.mbanucu.phonerouter.core.events;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for short-lived single-use SSE tickets. */
public final class SseTicketStoreTest {
  public static void main(String[] args) throws Exception {
    ticketIsUniqueAndCarriesExpiry();
    ticketRedeemsOnlyOnce();
    concurrentRedeemSucceedsExactlyOnce();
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

  private static void concurrentRedeemSucceedsExactlyOnce() throws Exception {
    SseTicketStore store = new SseTicketStore(60_000L, () -> 1_000L);
    String ticket = store.issue("token-a").ticket();
    int threads = 16;
    CountDownLatch start = new CountDownLatch(1);
    CountDownLatch done = new CountDownLatch(threads);
    List<Optional<String>> results = Collections.synchronizedList(new ArrayList<>());
    List<Thread> workers = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      Thread worker =
          new Thread(() -> {
            try {
              start.await();
              results.add(store.redeem(ticket));
            } catch (InterruptedException error) {
              Thread.currentThread().interrupt();
              results.add(Optional.of("interrupted"));
            } finally {
              done.countDown();
            }
          });
      workers.add(worker);
      worker.start();
    }
    start.countDown();
    assertTrue(done.await(5, TimeUnit.SECONDS), "ticket race threads did not finish");
    for (Thread worker : workers) {
      worker.join();
    }

    assertEquals(threads, results.size());
    long successes =
        results.stream().filter(result -> result.equals(Optional.of("token-a"))).count();
    assertEquals(1L, successes);
    long misses = results.stream().filter(Optional::isEmpty).count();
    assertEquals((long) threads - 1L, misses);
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
