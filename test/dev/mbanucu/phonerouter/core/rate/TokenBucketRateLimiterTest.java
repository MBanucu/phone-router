package dev.mbanucu.phonerouter.core.rate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for the per-address token bucket rate limiter. */
public final class TokenBucketRateLimiterTest {
  public static void main(String[] args) throws Exception {
    burstBeyondCapacityIsRejected();
    tokensRefillOverTime();
    separateAddressesHaveSeparateBuckets();
    refillDoesNotExceedCapacity();
    concurrentAcquireNeverOversells();
    System.out.println("PASS TokenBucketRateLimiterTest");
  }

  private static void concurrentAcquireNeverOversells() throws Exception {
    int capacity = 10;
    int threads = 64;
    TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(capacity, 1.0, () -> 0L);
    CountDownLatch start = new CountDownLatch(1);
    CountDownLatch done = new CountDownLatch(threads);
    AtomicInteger allowed = new AtomicInteger();
    AtomicInteger rejected = new AtomicInteger();
    List<Thread> workers = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      Thread worker =
          new Thread(() -> {
            try {
              start.await();
              TokenBucketRateLimiter.Decision decision = limiter.acquire("10.0.0.1");
              if (decision.allowed()) {
                allowed.incrementAndGet();
              } else {
                rejected.incrementAndGet();
              }
            } catch (InterruptedException error) {
              Thread.currentThread().interrupt();
            } finally {
              done.countDown();
            }
          });
      workers.add(worker);
      worker.start();
    }
    start.countDown();
    assertTrue(done.await(5, TimeUnit.SECONDS), "rate limiter race threads did not finish");
    for (Thread worker : workers) {
      worker.join();
    }

    assertEquals(capacity, allowed.get());
    assertEquals(threads - capacity, rejected.get());
  }

  private static void burstBeyondCapacityIsRejected() {
    AtomicLong clock = new AtomicLong();
    TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(3, 1.0, clock::get);

    assertAllowed(limiter.acquire("10.0.0.1"));
    assertAllowed(limiter.acquire("10.0.0.1"));
    assertAllowed(limiter.acquire("10.0.0.1"));

    TokenBucketRateLimiter.Decision rejected = limiter.acquire("10.0.0.1");

    assertRejected(rejected, 1);
  }

  private static void tokensRefillOverTime() {
    AtomicLong clock = new AtomicLong();
    TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(1, 2.0, clock::get);
    assertAllowed(limiter.acquire("10.0.0.1"));
    assertRejected(limiter.acquire("10.0.0.1"), 1);

    clock.addAndGet(500_000_000L);

    assertAllowed(limiter.acquire("10.0.0.1"));
  }

  private static void separateAddressesHaveSeparateBuckets() {
    AtomicLong clock = new AtomicLong();
    TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(1, 1.0, clock::get);
    assertAllowed(limiter.acquire("10.0.0.1"));
    assertRejected(limiter.acquire("10.0.0.1"), 1);

    assertAllowed(limiter.acquire("10.0.0.2"));
  }

  private static void refillDoesNotExceedCapacity() {
    AtomicLong clock = new AtomicLong();
    TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(2, 1.0, clock::get);
    clock.addAndGet(60_000_000_000L);

    assertAllowed(limiter.acquire("10.0.0.1"));
    assertAllowed(limiter.acquire("10.0.0.1"));
    assertRejected(limiter.acquire("10.0.0.1"), 1);
  }

  private static void assertAllowed(TokenBucketRateLimiter.Decision decision) {
    if (!decision.allowed()) {
      throw new AssertionError("expected request to be allowed but it was rejected");
    }
  }

  private static void assertRejected(
      TokenBucketRateLimiter.Decision decision, long expectedRetryAfterSeconds) {
    if (decision.allowed()) {
      throw new AssertionError("expected request to be rejected but it was allowed");
    }
    assertEquals(expectedRetryAfterSeconds, decision.retryAfterSeconds());
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
