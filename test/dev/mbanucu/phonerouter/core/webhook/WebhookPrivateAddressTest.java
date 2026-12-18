package dev.mbanucu.phonerouter.core.webhook;

import dev.mbanucu.phonerouter.core.events.EndpointEvent;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.net.InetAddress;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Leak-matrix tests for webhook event payloads sent outside the directory. */
public final class WebhookPrivateAddressTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;

  public static void main(String[] args) throws Exception {
    webhookPayloadOmitsPrivatePaths();
    webhookSkipsEventWhoseEndpointIsPrivate();
    System.out.println("PASS WebhookPrivateAddressTest");
  }

  private static void webhookPayloadOmitsPrivatePaths() throws Exception {
    AtomicReference<String> delivered = new AtomicReference<>();
    CountDownLatch done = new CountDownLatch(1);
    WebhookNotifier notifier =
        notifier(
            (url, secret, eventJson) -> {
              delivered.set(eventJson);
              done.countDown();
              return new WebhookResult(200);
            });
    notifier.subscribe(
        new WebhookSubscription("herdr", "https://example.com/hook", "shared-secret"));
    notifier.publish(
        new EndpointEvent(
            1, EndpointEvent.ENDPOINT_CHANGED, endpointWithPrivatePaths(), NOW));

    if (!done.await(2, TimeUnit.SECONDS)) {
      throw new AssertionError("webhook was not delivered");
    }
    String payload = delivered.get();
    assertContains(payload, "https://tunnel.example");
    assertNotContains(payload, "127.0.0.1:7681");
    assertNotContains(payload, "192.168.43.10:7681");
    assertNotContains(payload, "10.0.0.5:7681");
    assertNotContains(payload, "10.0.0.9:9999");
    assertNotContains(payload, "\"fallback\"");
  }

  private static void webhookSkipsEventWhoseEndpointIsPrivate() throws Exception {
    CountDownLatch done = new CountDownLatch(1);
    WebhookNotifier notifier =
        notifier(
            (url, secret, eventJson) -> {
              done.countDown();
              return new WebhookResult(200);
            });
    notifier.subscribe(
        new WebhookSubscription("herdr", "https://example.com/hook", "shared-secret"));
    notifier.publish(new EndpointEvent(1, EndpointEvent.ENDPOINT_CHANGED, privateEndpoint(), NOW));

    if (done.await(500, TimeUnit.MILLISECONDS)) {
      throw new AssertionError("webhook delivered an event naming a private endpoint");
    }
  }

  private static WebhookNotifier notifier(WebhookTransport transport) {
    WebhookDelivery delivery =
        new WebhookDelivery(
            transport,
            new WebhookTargetGuard(
                host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")}),
            new WebhookRetryPolicy(1, 1, 1),
            Thread::sleep);
    return new WebhookNotifier(delivery);
  }

  private static Endpoint endpointWithPrivatePaths() {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        2,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.of("http://10.0.0.5:7681"),
        List.of(
            new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.HOTSPOT, "192.168.43.10:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, "10.0.0.9:9999", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT)));
  }

  private static Endpoint privateEndpoint() {
    return new Endpoint(
        "herdr",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "http://192.168.43.10:7681",
        2,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of());
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("webhook payload leaked <" + forbidden + "> in <" + actual + ">");
    }
  }
}
