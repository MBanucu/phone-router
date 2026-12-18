package dev.mbanucu.phonerouter.core.rate;

import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for the per-address token bucket rate limiter. */
public final class TokenBucketRateLimiterTest {
  public static void main(String[] args) {
    burstBeyondCapacityIsRejected();
    tokensRefillOverTime();
    separateAddressesHaveSeparateBuckets();
    refillDoesNotExceedCapacity();
    System.out.println("PASS TokenBucketRateLimiterTest");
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

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
