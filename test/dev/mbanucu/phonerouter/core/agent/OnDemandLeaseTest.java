package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** JVM tests for the directory's on-demand lease request channel. */
public final class OnDemandLeaseTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long LEASE_EXPIRES_AT = NOW + 60_000L;

  public static void main(String[] args) throws Exception {
    requestDeliversMatchingResponseThroughBroker();
    wrongGadgetAndServiceResponsesAreIgnoredAndErrorFailsRequest();
    timedOutRequestFailsClosedAndIgnoresLateResponse();
    disconnectFailsPendingRequestsAndMissingConnectionFailsClosed();
    slowSinkDoesNotBlockOtherGadgets();
    wireMessagesValidateFailClosed();
    System.out.println("PASS OnDemandLeaseTest");
  }

  private static void requestDeliversMatchingResponseThroughBroker() throws Exception {
    AtomicLong now = new AtomicLong(NOW);
    OnDemandLeaseBroker broker = new OnDemandLeaseBroker(now::get, () -> "req-1");
    AtomicReference<String> sent = new AtomicReference<>();
    CountDownLatch sentLatch = new CountDownLatch(1);
    OnDemandLeaseBroker.Connection link =
        broker.connect(
            "laptop-agent",
            json -> {
              sent.set(json);
              sentLatch.countDown();
            });
    Result result = requestAsync(broker, "laptop-agent", "site.dir", 2_000L);
    assertTrue(sentLatch.await(2, TimeUnit.SECONDS), "request was not sent");
    JsonObject request = JsonObject.parse(sent.get());
    assertEquals("lease.request", request.requireString("type"));
    assertEquals("req-1", request.requireString("requestId"));
    assertEquals("site.dir", request.requireString("service"));
    assertEquals(NOW + 2_000L, request.requireLong("deadline"));
    assertEquals(1, broker.pendingCount());

    broker.deliver(
        "laptop-agent",
        JsonObject.parse(
            new OnDemandLeaseResponse(
                    "req-1",
                    "site.dir",
                    TunnelProvider.CLOUDFLARE_QUICK,
                    "https://lease.example",
                    4,
                    LEASE_EXPIRES_AT)
                .toJson()));
    result.await();
    assertEquals(
        Optional.of(
            new OnDemandLease(
                "site.dir",
                TunnelProvider.CLOUDFLARE_QUICK,
                "https://lease.example",
                4,
                LEASE_EXPIRES_AT)),
        result.get());
    assertEquals(0, broker.pendingCount());
    link.close();
  }

  private static void wrongGadgetAndServiceResponsesAreIgnoredAndErrorFailsRequest()
      throws Exception {
    AtomicLong now = new AtomicLong(NOW);
    OnDemandLeaseBroker broker = new OnDemandLeaseBroker(now::get, () -> "req-2");
    CountDownLatch sentLatch = new CountDownLatch(1);
    broker.connect(
        "laptop-agent",
        json -> {
          sentLatch.countDown();
        });
    Result result = requestAsync(broker, "laptop-agent", "site.dir", 2_000L);
    assertTrue(sentLatch.await(2, TimeUnit.SECONDS), "request was not sent");
    String response =
        new OnDemandLeaseResponse(
                "req-2",
                "site.dir",
                TunnelProvider.CLOUDFLARE_QUICK,
                "https://lease.example",
                4,
                LEASE_EXPIRES_AT)
            .toJson();
    broker.deliver("other-agent", JsonObject.parse(response));
    broker.deliver(
        "laptop-agent",
        JsonObject.parse(
            new OnDemandLeaseResponse(
                    "req-2",
                    "other.dir",
                    TunnelProvider.CLOUDFLARE_QUICK,
                    "https://lease.example",
                    4,
                    LEASE_EXPIRES_AT)
                .toJson()));
    assertEquals(1, broker.pendingCount());
    assertTrue(!result.finished(), "foreign or mismatched response must not complete request");

    broker.deliver(
        "laptop-agent",
        JsonObject.parse(
            new OnDemandLeaseError("req-2", "site.dir", "unavailable", "lease unavailable")
                .toJson()));
    result.await();
    assertEquals(Optional.empty(), result.get());
    assertEquals(0, broker.pendingCount());
  }

  private static void timedOutRequestFailsClosedAndIgnoresLateResponse() throws Exception {
    OnDemandLeaseBroker broker =
        new OnDemandLeaseBroker(System::currentTimeMillis, () -> "req-timeout");
    CountDownLatch sentLatch = new CountDownLatch(1);
    broker.connect(
        "laptop-agent",
        json -> {
          sentLatch.countDown();
        });
    Optional<OnDemandLease> result = broker.request("laptop-agent", "site.dir", 40L);
    assertTrue(sentLatch.await(2, TimeUnit.SECONDS), "request was not sent");
    assertEquals(Optional.empty(), result);
    assertEquals(0, broker.pendingCount());
    broker.deliver(
        "laptop-agent",
        JsonObject.parse(
            new OnDemandLeaseResponse(
                    "req-timeout",
                    "site.dir",
                    TunnelProvider.CLOUDFLARE_QUICK,
                    "https://late.example",
                    4,
                    System.currentTimeMillis() + 60_000L)
                .toJson()));
    assertEquals(0, broker.pendingCount());
  }

  private static void disconnectFailsPendingRequestsAndMissingConnectionFailsClosed()
      throws Exception {
    AtomicLong now = new AtomicLong(NOW);
    OnDemandLeaseBroker broker = new OnDemandLeaseBroker(now::get, () -> "req-close");
    CountDownLatch sentLatch = new CountDownLatch(1);
    OnDemandLeaseBroker.Connection link =
        broker.connect(
            "laptop-agent",
            json -> {
              sentLatch.countDown();
            });
    Result result = requestAsync(broker, "laptop-agent", "site.dir", 5_000L);
    assertTrue(sentLatch.await(2, TimeUnit.SECONDS), "request was not sent");
    link.close();
    result.await();
    assertEquals(Optional.empty(), result.get());
    assertEquals(0, broker.pendingCount());
    assertEquals(Optional.empty(), broker.request("laptop-agent", "site.dir", 100L));

    OnDemandLeaseBroker replaced = new OnDemandLeaseBroker(now::get, () -> "req-replace");
    CountDownLatch oldSent = new CountDownLatch(1);
    OnDemandLeaseBroker.Connection oldLink =
        replaced.connect(
            "laptop-agent",
            json -> {
              oldSent.countDown();
            });
    Result oldRequest = requestAsync(replaced, "laptop-agent", "site.dir", 5_000L);
    assertTrue(oldSent.await(2, TimeUnit.SECONDS), "request was not sent");
    OnDemandLeaseBroker.Connection newLink = replaced.connect("laptop-agent", json -> {});
    oldRequest.await();
    assertEquals(Optional.empty(), oldRequest.get());
    newLink.close();
    oldLink.close();
  }

  private static void slowSinkDoesNotBlockOtherGadgets() throws Exception {
    AtomicLong now = new AtomicLong(NOW);
    OnDemandLeaseBroker broker =
        new OnDemandLeaseBroker(
            now::get,
            new java.util.function.Supplier<>() {
              private int next;

              @Override
              public String get() {
                next++;
                return "req-" + next;
              }
            });
    CountDownLatch slowEntered = new CountDownLatch(1);
    CountDownLatch releaseSlow = new CountDownLatch(1);
    broker.connect(
        "slow-agent",
        json -> {
          slowEntered.countDown();
          try {
            releaseSlow.await(3, TimeUnit.SECONDS);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", interrupted);
          }
        });
    Result slowResult = requestAsync(broker, "slow-agent", "slow.dir", 3_000L);
    assertTrue(slowEntered.await(2, TimeUnit.SECONDS), "slow sink was not entered");

    AtomicReference<String> fastSent = new AtomicReference<>();
    broker.connect("fast-agent", fastSent::set);
    Result fastResult = requestAsync(broker, "fast-agent", "fast.dir", 2_000L);
    waitUntil(() -> fastSent.get() != null, 2_000L);
    JsonObject fastRequest = JsonObject.parse(fastSent.get());
    String fastRequestId = fastRequest.requireString("requestId");
    broker.deliver(
        "fast-agent",
        JsonObject.parse(
            new OnDemandLeaseResponse(
                    fastRequestId,
                    "fast.dir",
                    TunnelProvider.PINGGY,
                    "https://fast.example",
                    1,
                    LEASE_EXPIRES_AT)
                .toJson()));
    fastResult.await();
    assertEquals(true, fastResult.get().isPresent());
    assertEquals("https://fast.example", fastResult.get().get().endpoint());

    releaseSlow.countDown();
    broker.deliver(
        "slow-agent",
        JsonObject.parse(
            new OnDemandLeaseError("req-1", "slow.dir", "unavailable", "lease unavailable")
                .toJson()));
    slowResult.await();
    assertEquals(Optional.empty(), slowResult.get());
  }

  private static void wireMessagesValidateFailClosed() {
    OnDemandLeaseRequest request = new OnDemandLeaseRequest("req-wire", "site.dir", NOW + 1_000L);
    assertEquals(request, OnDemandLeaseRequest.fromJson(request.toJson()));
    assertInvalid(() ->
        OnDemandLeaseRequest.fromJson(
            "{\"type\":\"lease.request\",\"requestId\":\"r\",\"service\":\"site.dir\",\"deadline\":1,\"extra\":true}"));
    assertInvalid(() ->
        OnDemandLeaseRequest.fromJson(
            "{\"type\":\"lease.request\",\"requestId\":\"r\",\"service\":\"site.dir\"}"));
    assertInvalid(() -> new OnDemandLeaseRequest("r", "site.dir", 0L));
    assertInvalid(() -> new OnDemandLeaseRequest("", "site.dir", 1L));
    assertInvalid(() -> new OnDemandLeaseRequest("r", "Bad Name", 1L));
    assertInvalid(() -> new OnDemandLeaseRequest("r\n", "site.dir", 1L));

    OnDemandLeaseResponse response =
        new OnDemandLeaseResponse(
            "req-wire",
            "site.dir",
            TunnelProvider.CLOUDFLARE_QUICK,
            "https://lease.example",
            2,
            LEASE_EXPIRES_AT);
    assertEquals(response, OnDemandLeaseResponse.fromJson(response.toJson()));
    assertEquals(
        new OnDemandLease(
            "site.dir",
            TunnelProvider.CLOUDFLARE_QUICK,
            "https://lease.example",
            2,
            LEASE_EXPIRES_AT),
        response.toLease());
    assertInvalid(() ->
        OnDemandLeaseResponse.fromJson(
            "{\"type\":\"lease.response\",\"requestId\":\"r\",\"service\":\"site.dir\",\"provider\":\"cloudflare-quick\",\"endpoint\":\"https://x.example\",\"generation\":1,\"expiresAt\":1,\"extra\":1}"));
    assertInvalid(() ->
        OnDemandLeaseResponse.fromJson(
            "{\"type\":\"lease.response\",\"requestId\":\"r\",\"service\":\"site.dir\",\"provider\":\"auto\",\"endpoint\":\"https://x.example\",\"generation\":1,\"expiresAt\":1}"));
    assertInvalid(() ->
        OnDemandLeaseResponse.fromJson(
            "{\"type\":\"lease.response\",\"requestId\":\"r\",\"service\":\"site.dir\",\"provider\":\"cloudflare-quick\",\"endpoint\":\"ftp://x.example\",\"generation\":1,\"expiresAt\":1}"));
    assertInvalid(() ->
        OnDemandLeaseResponse.fromJson(
            "{\"type\":\"lease.response\",\"requestId\":\"r\",\"service\":\"site.dir\",\"provider\":\"cloudflare-quick\",\"endpoint\":\"https://x.example\",\"generation\":0,\"expiresAt\":1}"));
    assertInvalid(
        () -> new OnDemandLease("site.dir", TunnelProvider.AUTO, "https://x.example", 1, 1L));

    OnDemandLeaseError error =
        new OnDemandLeaseError("req-wire", "site.dir", "unavailable", "down");
    assertEquals(error, OnDemandLeaseError.fromJson(error.toJson()));
    assertInvalid(() ->
        OnDemandLeaseError.fromJson(
            "{\"type\":\"lease.error\",\"requestId\":\"r\",\"service\":\"site.dir\",\"code\":\"\",\"reason\":\"x\"}"));
    assertInvalid(() ->
        OnDemandLeaseError.fromJson(
            "{\"type\":\"lease.error\",\"requestId\":\"r\",\"service\":\"site.dir\",\"code\":\"unavailable\",\"reason\":\"bad\\nreason\"}"));
    assertInvalid(() ->
        OnDemandLeaseError.fromJson(
            "{\"type\":\"lease.error\",\"requestId\":\"r\",\"service\":\"site.dir\",\"code\":\"unavailable\",\"reason\":\"x\",\"extra\":1}"));
  }

  private static final class Result {
    private final Thread thread;
    private final AtomicReference<Optional<OnDemandLease>> value =
        new AtomicReference<>(Optional.empty());
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final CountDownLatch done = new CountDownLatch(1);

    Result(OnDemandLeaseBroker broker, String gadget, String service, long timeoutMillis) {
      thread =
          new Thread(() -> {
            try {
              value.set(broker.request(gadget, service, timeoutMillis));
            } catch (Throwable error) {
              failure.set(error);
            } finally {
              done.countDown();
            }
          });
      thread.start();
    }

    void await() throws Exception {
      assertTrue(done.await(3, TimeUnit.SECONDS), "request thread did not finish");
      Throwable error = failure.get();
      if (error != null) {
        throw new AssertionError("request failed", error);
      }
    }

    boolean finished() {
      return done.getCount() == 0;
    }

    Optional<OnDemandLease> get() throws Exception {
      await();
      return value.get();
    }
  }

  private static Result requestAsync(
      OnDemandLeaseBroker broker, String gadget, String service, long timeoutMillis) {
    return new Result(broker, gadget, service, timeoutMillis);
  }

  private static void waitUntil(Check check, long timeoutMillis) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
    while (!check.ok()) {
      if (System.nanoTime() >= deadline) {
        throw new AssertionError("condition not met before timeout");
      }
      Thread.sleep(5);
    }
  }

  @FunctionalInterface
  private interface Check {
    boolean ok();
  }

  private static void assertInvalid(Runnable action) {
    try {
      action.run();
    } catch (IllegalArgumentException expected) {
      return;
    }
    throw new AssertionError("expected IllegalArgumentException");
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
