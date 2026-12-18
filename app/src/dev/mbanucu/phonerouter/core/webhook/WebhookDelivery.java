package dev.mbanucu.phonerouter.core.webhook;

import java.io.IOException;
import java.util.Objects;

/** Delivers a webhook event with a capped exponential backoff and the SSRF target guard. */
public final class WebhookDelivery {
  @FunctionalInterface
  interface Sleeper {
    void sleep(long millis) throws InterruptedException;
  }

  private final WebhookTransport transport;
  private final WebhookTargetGuard guard;
  private final WebhookRetryPolicy policy;
  private final Sleeper sleeper;

  public WebhookDelivery() {
    this(new WebhookPoster());
  }

  public WebhookDelivery(WebhookTransport transport) {
    this(transport, new WebhookTargetGuard(), WebhookRetryPolicy.defaults(), Thread::sleep);
  }

  WebhookDelivery(
      WebhookTransport transport,
      WebhookTargetGuard guard,
      WebhookRetryPolicy policy,
      Sleeper sleeper) {
    this.transport = Objects.requireNonNull(transport, "transport");
    this.guard = Objects.requireNonNull(guard, "guard");
    this.policy = Objects.requireNonNull(policy, "policy");
    this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
  }

  /** Returns the last receiver result, or rethrows the last network failure after the retry cap. */
  public WebhookResult post(String url, String secret, String eventJson) throws IOException {
    WebhookTargetGuard.AllowedTarget target = guard.resolveAllowed(url);
    for (int attempt = 1; ; attempt++) {
      try {
        WebhookResult result = transport.post(target, secret, eventJson);
        if (result.accepted() || !policy.shouldRetry(result) || attempt == policy.maxAttempts()) {
          return result;
        }
      } catch (IOException failure) {
        if (attempt == policy.maxAttempts()) {
          throw failure;
        }
      }
      waitBeforeRetry(attempt);
    }
  }

  private void waitBeforeRetry(int failedAttempt) throws IOException {
    long delayMillis = policy.delayMillisBeforeRetry(failedAttempt);
    try {
      sleeper.sleep(delayMillis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("webhook retry interrupted", interrupted);
    }
  }
}
