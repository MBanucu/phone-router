package dev.mbanucu.phonerouter.core.rate;

import dev.mbanucu.phonerouter.core.http.ClientIdentity;
import dev.mbanucu.phonerouter.core.http.Request;
import java.util.Objects;

/** Throttles failed auth attempts with a global bucket plus a per-client-identity bucket. */
public final class FailedAuthThrottle {
  private static final int DEFAULT_GLOBAL_BURST = 30;
  private static final double DEFAULT_GLOBAL_REFILL_PER_SECOND = 1.0;
  private static final int DEFAULT_IDENTITY_BURST = 5;
  private static final double DEFAULT_IDENTITY_REFILL_PER_SECOND = 0.2;
  private static final String GLOBAL_KEY = "global";

  private final TokenBucketRateLimiter global;
  private final TokenBucketRateLimiter perIdentity;

  public FailedAuthThrottle() {
    this(
        new TokenBucketRateLimiter(
            DEFAULT_GLOBAL_BURST, DEFAULT_GLOBAL_REFILL_PER_SECOND, System::nanoTime),
        new TokenBucketRateLimiter(
            DEFAULT_IDENTITY_BURST, DEFAULT_IDENTITY_REFILL_PER_SECOND, System::nanoTime));
  }

  public FailedAuthThrottle(TokenBucketRateLimiter global, TokenBucketRateLimiter perIdentity) {
    this.global = Objects.requireNonNull(global, "global");
    this.perIdentity = Objects.requireNonNull(perIdentity, "perIdentity");
  }

  /** Records one failed auth attempt for the request's client identity. */
  public TokenBucketRateLimiter.Decision recordFailure(Request request) {
    Objects.requireNonNull(request, "request");
    return recordFailure(ClientIdentity.of(request));
  }

  /** Records one failed auth attempt; both the identity and global buckets must allow it. */
  public TokenBucketRateLimiter.Decision recordFailure(String identity) {
    TokenBucketRateLimiter.Decision identityDecision = perIdentity.acquire(identity);
    if (!identityDecision.allowed()) {
      return identityDecision;
    }
    return global.acquire(GLOBAL_KEY);
  }
}
