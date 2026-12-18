package dev.mbanucu.phonerouter.core.webhook;

/** JVM tests for webhook retry caps and exponential backoff. */
public final class WebhookRetryPolicyTest {
  public static void main(String[] args) {
    defaultsCapAttemptsAndExponentialBackoff();
    exponentialDelayStopsAtMaximum();
    retriesOnlyTransientStatuses();
    rejectsInvalidConfiguration();
    System.out.println("PASS WebhookRetryPolicyTest");
  }

  private static void defaultsCapAttemptsAndExponentialBackoff() {
    WebhookRetryPolicy policy = WebhookRetryPolicy.defaults();

    assertEquals(4, policy.maxAttempts());
    assertEquals(1_000L, policy.delayMillisBeforeRetry(1));
    assertEquals(2_000L, policy.delayMillisBeforeRetry(2));
    assertEquals(4_000L, policy.delayMillisBeforeRetry(3));
  }

  private static void exponentialDelayStopsAtMaximum() {
    WebhookRetryPolicy policy = new WebhookRetryPolicy(10, 500L, 3_000L);

    assertEquals(500L, policy.delayMillisBeforeRetry(1));
    assertEquals(1_000L, policy.delayMillisBeforeRetry(2));
    assertEquals(2_000L, policy.delayMillisBeforeRetry(3));
    assertEquals(3_000L, policy.delayMillisBeforeRetry(4));
    assertEquals(3_000L, policy.delayMillisBeforeRetry(100));
  }

  private static void retriesOnlyTransientStatuses() {
    WebhookRetryPolicy policy = WebhookRetryPolicy.defaults();

    assertTrue(policy.shouldRetry(new WebhookResult(429)), "429 must retry");
    assertTrue(policy.shouldRetry(new WebhookResult(500)), "500 must retry");
    assertTrue(policy.shouldRetry(new WebhookResult(503)), "503 must retry");
    assertTrue(policy.shouldRetry(new WebhookResult(599)), "599 must retry");
    assertTrue(!policy.shouldRetry(new WebhookResult(400)), "400 must not retry");
    assertTrue(!policy.shouldRetry(new WebhookResult(404)), "404 must not retry");
    assertTrue(!policy.shouldRetry(new WebhookResult(302)), "302 must not retry");
    assertTrue(!policy.shouldRetry(new WebhookResult(200)), "200 must not retry");
    assertTrue(!policy.shouldRetry(new WebhookResult(204)), "204 must not retry");
  }

  private static void rejectsInvalidConfiguration() {
    assertThrows(IllegalArgumentException.class, () -> new WebhookRetryPolicy(0, 1_000L, 30_000L));
    assertThrows(IllegalArgumentException.class, () -> new WebhookRetryPolicy(4, 0L, 30_000L));
    assertThrows(IllegalArgumentException.class, () -> new WebhookRetryPolicy(4, 1_000L, 500L));

    WebhookRetryPolicy policy = WebhookRetryPolicy.defaults();
    assertThrows(IllegalArgumentException.class, () -> policy.delayMillisBeforeRetry(0));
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

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }
}
