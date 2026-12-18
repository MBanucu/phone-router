package dev.mbanucu.phonerouter.core.webhook;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for retrying webhook delivery with capped backoff and an SSRF guard. */
public final class WebhookRetryTest {
  private static final String URL = "https://example.com/hook";
  private static final String SECRET = "webhook-shared-secret";
  private static final String EVENT_JSON = "{\"type\":\"endpoint.changed\",\"service\":\"herdr\"}";

  public static void main(String[] args) throws Exception {
    retriesTransientStatusWithBackoff();
    returnsLastResultAfterMaxAttempts();
    doesNotRetryClientError();
    retriesNetworkFailureUntilSuccess();
    propagatesNetworkFailureAfterMaxAttempts();
    rejectsForbiddenTargetBeforeSending();
    interruptedBackoffStopsDelivery();
    resolvesAndChecksTargetOncePerDelivery();
    System.out.println("PASS WebhookRetryTest");
  }

  private static void retriesTransientStatusWithBackoff() throws Exception {
    List<Long> waits = new ArrayList<>();
    List<String> urls = new ArrayList<>();
    AtomicInteger calls = new AtomicInteger();
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          urls.add(url);
          assertEquals(SECRET, secret);
          assertEquals(EVENT_JSON, eventJson);
          int call = calls.incrementAndGet();
          if (call == 1) {
            return new WebhookResult(503);
          }
          if (call == 2) {
            return new WebhookResult(429);
          }
          return new WebhookResult(200);
        };

    WebhookResult result =
        delivery(transport, WebhookRetryPolicy.defaults(), waits).post(URL, SECRET, EVENT_JSON);

    assertTrue(result.accepted(), "final 200 must be accepted");
    assertEquals(200, result.status());
    assertEquals(3, calls.get());
    assertEquals(List.of(URL, URL, URL), urls);
    assertEquals(List.of(1_000L, 2_000L), waits);
  }

  private static void returnsLastResultAfterMaxAttempts() throws Exception {
    List<Long> waits = new ArrayList<>();
    AtomicInteger calls = new AtomicInteger();
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          calls.incrementAndGet();
          return new WebhookResult(503);
        };
    WebhookRetryPolicy policy = new WebhookRetryPolicy(3, 500L, 5_000L);

    WebhookResult result = delivery(transport, policy, waits).post(URL, SECRET, EVENT_JSON);

    assertTrue(!result.accepted(), "exhausted 503 must not be accepted");
    assertEquals(503, result.status());
    assertEquals(3, calls.get());
    assertEquals(List.of(500L, 1_000L), waits);
  }

  private static void doesNotRetryClientError() throws Exception {
    List<Long> waits = new ArrayList<>();
    AtomicInteger calls = new AtomicInteger();
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          calls.incrementAndGet();
          return new WebhookResult(400);
        };

    WebhookResult result =
        delivery(transport, WebhookRetryPolicy.defaults(), waits).post(URL, SECRET, EVENT_JSON);

    assertTrue(!result.accepted(), "400 must not be accepted");
    assertEquals(400, result.status());
    assertEquals(1, calls.get());
    assertEquals(List.of(), waits);
  }

  private static void retriesNetworkFailureUntilSuccess() throws Exception {
    List<Long> waits = new ArrayList<>();
    AtomicInteger calls = new AtomicInteger();
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          if (calls.incrementAndGet() <= 2) {
            throw new IOException("receiver down");
          }
          return new WebhookResult(201);
        };

    WebhookResult result =
        delivery(transport, WebhookRetryPolicy.defaults(), waits).post(URL, SECRET, EVENT_JSON);

    assertTrue(result.accepted(), "recovered 201 must be accepted");
    assertEquals(201, result.status());
    assertEquals(3, calls.get());
    assertEquals(List.of(1_000L, 2_000L), waits);
  }

  private static void propagatesNetworkFailureAfterMaxAttempts() throws Exception {
    List<Long> waits = new ArrayList<>();
    AtomicInteger calls = new AtomicInteger();
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          calls.incrementAndGet();
          throw new IOException("receiver unreachable");
        };
    WebhookRetryPolicy policy = new WebhookRetryPolicy(2, 250L, 1_000L);

    try {
      delivery(transport, policy, waits).post(URL, SECRET, EVENT_JSON);
      throw new AssertionError("expected IOException after exhausted retries");
    } catch (IOException expected) {
      assertEquals("receiver unreachable", expected.getMessage());
    }

    assertEquals(2, calls.get());
    assertEquals(List.of(250L), waits);
  }

  private static void rejectsForbiddenTargetBeforeSending() throws Exception {
    List<Long> waits = new ArrayList<>();
    AtomicInteger calls = new AtomicInteger();
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          calls.incrementAndGet();
          return new WebhookResult(200);
        };
    WebhookTargetGuard guard = guardResolvingTo("127.0.0.1");

    try {
      new WebhookDelivery(transport, guard, WebhookRetryPolicy.defaults(), waits::add)
          .post("http://127.0.0.1/hook", SECRET, EVENT_JSON);
      throw new AssertionError("expected forbidden webhook target rejection");
    } catch (IllegalArgumentException expected) {
      assertTrue(expected.getMessage().contains("forbidden"), expected.getMessage());
    }

    assertEquals(0, calls.get());
    assertEquals(List.of(), waits);
  }

  private static void interruptedBackoffStopsDelivery() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          calls.incrementAndGet();
          return new WebhookResult(503);
        };

    try {
      new WebhookDelivery(
              transport,
              guardAllowingPublic(),
              WebhookRetryPolicy.defaults(),
              millis -> {
                throw new InterruptedException("stop");
              })
          .post(URL, SECRET, EVENT_JSON);
      throw new AssertionError("expected IOException when retry wait is interrupted");
    } catch (IOException expected) {
      assertTrue(Thread.currentThread().isInterrupted(), "interrupt flag must be restored");
      Thread.interrupted();
    }

    assertEquals(1, calls.get());
  }

  private static void resolvesAndChecksTargetOncePerDelivery() throws Exception {
    List<Long> waits = new ArrayList<>();
    AtomicInteger resolves = new AtomicInteger();
    AtomicInteger calls = new AtomicInteger();
    WebhookTargetGuard guard =
        new WebhookTargetGuard(host -> {
          resolves.incrementAndGet();
          return new InetAddress[] {InetAddress.getByName("93.184.216.34")};
        });
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          calls.incrementAndGet();
          return new WebhookResult(503);
        };

    WebhookResult result =
        new WebhookDelivery(transport, guard, new WebhookRetryPolicy(3, 500L, 5_000L), waits::add)
            .post(URL, SECRET, EVENT_JSON);

    assertEquals(503, result.status());
    assertEquals(3, calls.get());
    assertEquals(1, resolves.get());
  }

  private static WebhookDelivery delivery(
      WebhookTransport transport, WebhookRetryPolicy policy, List<Long> waits) throws Exception {
    return new WebhookDelivery(transport, guardAllowingPublic(), policy, waits::add);
  }

  private static WebhookTargetGuard guardAllowingPublic() throws UnknownHostException {
    return guardResolvingTo("93.184.216.34");
  }

  private static WebhookTargetGuard guardResolvingTo(String address) {
    return new WebhookTargetGuard(host -> new InetAddress[] {InetAddress.getByName(address)});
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
