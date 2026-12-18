package dev.mbanucu.phonerouter.core.rate;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Per-address token bucket rate limiter. */
public final class TokenBucketRateLimiter {
  public record Decision(boolean allowed, long retryAfterSeconds) {
    public Decision {
      if (retryAfterSeconds < 0) {
        throw new IllegalArgumentException("retryAfterSeconds must be >= 0: " + retryAfterSeconds);
      }
    }
  }

  private static final int MAX_TRACKED_ADDRESSES = 1024;
  private static final long IDLE_NANOS = 10 * 60 * 1_000_000_000L;
  private static final double NANOS_PER_SECOND = 1_000_000_000.0;

  private final int capacity;
  private final double refillPerSecond;
  private final LongSupplier nanoClock;
  private final Map<String, Bucket> buckets = new HashMap<>();

  public TokenBucketRateLimiter(int capacity, double refillPerSecond, LongSupplier nanoClock) {
    if (capacity < 1) {
      throw new IllegalArgumentException("capacity must be >= 1: " + capacity);
    }
    if (!(refillPerSecond > 0) || Double.isInfinite(refillPerSecond)) {
      throw new IllegalArgumentException(
          "refillPerSecond must be finite and > 0: " + refillPerSecond);
    }
    this.capacity = capacity;
    this.refillPerSecond = refillPerSecond;
    this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
  }

  public synchronized Decision acquire(String address) {
    if (address == null || address.isBlank()) {
      throw new IllegalArgumentException("address must not be blank");
    }
    long now = nanoClock.getAsLong();
    removeIdleBuckets(now);
    Bucket bucket = buckets.computeIfAbsent(address, key -> new Bucket(capacity, now));
    bucket.lastSeenNanos = now;
    return bucket.takeToken(now, refillPerSecond);
  }

  private void removeIdleBuckets(long now) {
    if (buckets.size() < MAX_TRACKED_ADDRESSES) {
      return;
    }
    buckets.values().removeIf(bucket -> now - bucket.lastSeenNanos > IDLE_NANOS);
  }

  private static final class Bucket {
    private final int capacity;
    private double tokens;
    private long lastRefillNanos;
    private long lastSeenNanos;

    private Bucket(int capacity, long now) {
      this.capacity = capacity;
      this.tokens = capacity;
      this.lastRefillNanos = now;
      this.lastSeenNanos = now;
    }

    private Decision takeToken(long now, double refillPerSecond) {
      refill(now, refillPerSecond);
      if (tokens >= 1.0) {
        tokens -= 1.0;
        return new Decision(true, 0);
      }
      double missingTokens = 1.0 - tokens;
      long waitSeconds = (long) Math.ceil(missingTokens / refillPerSecond);
      return new Decision(false, Math.max(1, waitSeconds));
    }

    private void refill(long now, double refillPerSecond) {
      long elapsedNanos = now - lastRefillNanos;
      if (elapsedNanos <= 0) {
        return;
      }
      double elapsedSeconds = elapsedNanos / NANOS_PER_SECOND;
      tokens = Math.min(capacity, tokens + elapsedSeconds * refillPerSecond);
      lastRefillNanos = now;
    }
  }
}
