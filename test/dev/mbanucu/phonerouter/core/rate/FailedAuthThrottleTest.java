package dev.mbanucu.phonerouter.core.rate;

import dev.mbanucu.phonerouter.core.http.Request;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for failed-auth throttling with global and per-identity buckets. */
public final class FailedAuthThrottleTest {
  public static void main(String[] args) {
    perIdentityBurstIsThrottled();
    separateIdentitiesHaveSeparateBuckets();
    globalBucketCapsFailuresAcrossIdentities();
    forwardedAddressSeparatesClientsBehindLoopbackProxy();
    System.out.println("PASS FailedAuthThrottleTest");
  }

  private static void perIdentityBurstIsThrottled() {
    AtomicLong clock = new AtomicLong();
    FailedAuthThrottle throttle = throttle(10, 2, clock);

    assertAllowed(throttle.recordFailure("203.0.113.1"));
    assertAllowed(throttle.recordFailure("203.0.113.1"));
    TokenBucketRateLimiter.Decision rejected = throttle.recordFailure("203.0.113.1");

    assertRejected(rejected, 2);
  }

  private static void separateIdentitiesHaveSeparateBuckets() {
    AtomicLong clock = new AtomicLong();
    FailedAuthThrottle throttle = throttle(10, 1, clock);
    throttle.recordFailure("203.0.113.1");

    assertRejected(throttle.recordFailure("203.0.113.1"), 2);
    assertAllowed(throttle.recordFailure("203.0.113.2"));
  }

  private static void globalBucketCapsFailuresAcrossIdentities() {
    AtomicLong clock = new AtomicLong();
    FailedAuthThrottle throttle = throttle(2, 5, clock);

    assertAllowed(throttle.recordFailure("203.0.113.1"));
    assertAllowed(throttle.recordFailure("203.0.113.2"));
    assertRejected(throttle.recordFailure("203.0.113.3"), 1);
  }

  private static void forwardedAddressSeparatesClientsBehindLoopbackProxy() {
    AtomicLong clock = new AtomicLong();
    FailedAuthThrottle throttle = throttle(10, 1, clock);
    Request first = forwarded("203.0.113.1");
    Request second = forwarded("203.0.113.2");
    throttle.recordFailure(first);

    assertRejected(throttle.recordFailure(first), 2);
    assertAllowed(throttle.recordFailure(second));
  }

  private static FailedAuthThrottle throttle(
      long globalBurst, long identityBurst, AtomicLong clock) {
    return new FailedAuthThrottle(
        new TokenBucketRateLimiter((int) globalBurst, 1.0, clock::get),
        new TokenBucketRateLimiter((int) identityBurst, 0.5, clock::get));
  }

  private static Request forwarded(String clientAddress) {
    return new Request(
        "POST", "/_login", Map.of("X-Forwarded-For", clientAddress), new byte[0], "127.0.0.1");
  }

  private static void assertAllowed(TokenBucketRateLimiter.Decision decision) {
    if (!decision.allowed()) {
      throw new AssertionError("expected failure to be recorded, but it was throttled");
    }
  }

  private static void assertRejected(
      TokenBucketRateLimiter.Decision decision, long expectedRetryAfterSeconds) {
    if (decision.allowed()) {
      throw new AssertionError("expected failure to be throttled, but it was allowed");
    }
    if (decision.retryAfterSeconds() != expectedRetryAfterSeconds) {
      throw new AssertionError(
          "expected Retry-After <"
              + expectedRetryAfterSeconds
              + "> but was <"
              + decision.retryAfterSeconds()
              + ">");
    }
  }
}
