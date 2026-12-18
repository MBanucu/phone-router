package dev.mbanucu.phonerouter.core.webhook;

/** Retry cap and exponential backoff for webhook deliveries. */
public final class WebhookRetryPolicy {
  private static final int DEFAULT_MAX_ATTEMPTS = 4;
  private static final long DEFAULT_BASE_DELAY_MILLIS = 1_000L;
  private static final long DEFAULT_MAX_DELAY_MILLIS = 30_000L;

  private final int maxAttempts;
  private final long baseDelayMillis;
  private final long maxDelayMillis;

  public static WebhookRetryPolicy defaults() {
    return new WebhookRetryPolicy(
        DEFAULT_MAX_ATTEMPTS, DEFAULT_BASE_DELAY_MILLIS, DEFAULT_MAX_DELAY_MILLIS);
  }

  public WebhookRetryPolicy(int maxAttempts, long baseDelayMillis, long maxDelayMillis) {
    if (maxAttempts < 1) {
      throw new IllegalArgumentException("maxAttempts must be at least 1: " + maxAttempts);
    }
    if (baseDelayMillis < 1) {
      throw new IllegalArgumentException("baseDelayMillis must be positive: " + baseDelayMillis);
    }
    if (maxDelayMillis < baseDelayMillis) {
      throw new IllegalArgumentException(
          "maxDelayMillis must not be below baseDelayMillis: " + maxDelayMillis);
    }
    this.maxAttempts = maxAttempts;
    this.baseDelayMillis = baseDelayMillis;
    this.maxDelayMillis = maxDelayMillis;
  }

  public int maxAttempts() {
    return maxAttempts;
  }

  /** Retries only transient receiver failures: 429 and 5xx. */
  public boolean shouldRetry(WebhookResult result) {
    int status = result.status();
    return status == 429 || (status >= 500 && status <= 599);
  }

  /** Backoff before the next attempt, doubled per failed attempt and capped. */
  public long delayMillisBeforeRetry(int failedAttempt) {
    if (failedAttempt < 1) {
      throw new IllegalArgumentException("failedAttempt must be at least 1: " + failedAttempt);
    }
    long delay = baseDelayMillis;
    for (int step = 1; step < failedAttempt && delay < maxDelayMillis; step++) {
      delay = delay > maxDelayMillis / 2 ? maxDelayMillis : delay * 2;
    }
    return delay;
  }
}
