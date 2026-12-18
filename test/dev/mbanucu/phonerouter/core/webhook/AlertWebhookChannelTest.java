package dev.mbanucu.phonerouter.core.webhook;

import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.alert.AlertWebhookTarget;
import dev.mbanucu.phonerouter.core.alert.WebhookAlertChannel;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.io.IOException;
import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicReference;

/** JVM tests for the webhook alert channel through the SSRF-guarded WebhookDelivery path. */
public final class AlertWebhookChannelTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    deliversSafeSignedAlertPayload();
    rejectsNon2xxResponse();
    System.out.println("PASS AlertWebhookChannelTest");
  }

  private static void deliversSafeSignedAlertPayload() throws Exception {
    AtomicReference<String> delivered = new AtomicReference<>();
    WebhookDelivery delivery =
        delivery((url, secret, eventJson) -> {
          delivered.set(eventJson);
          return new WebhookResult(200);
        });
    WebhookAlertChannel channel =
        new WebhookAlertChannel(
            delivery, new AlertWebhookTarget("https://alerts.example/hook", "super-secret"));

    channel.deliver(AlertEvent.leak("herdr", NOW, "handover-leak"));

    JsonObject payload = JsonObject.parse(delivered.get());
    if (!"leak".equals(payload.requireString("type"))) {
      throw new AssertionError("expected leak alert type");
    }
    if (!"herdr".equals(payload.requireString("service"))) {
      throw new AssertionError("expected herdr service");
    }
    assertNotContains(delivered.get(), "super-secret");
    assertNotContains(delivered.get(), "10.0.0.5");
    assertNotContains(delivered.get(), "192.168.");
    assertNotContains(delivered.get(), "http://");
    assertNotContains(delivered.get(), "https://");
  }

  private static void rejectsNon2xxResponse() {
    WebhookDelivery delivery = delivery((url, secret, eventJson) -> new WebhookResult(500));
    WebhookAlertChannel channel =
        new WebhookAlertChannel(
            delivery, new AlertWebhookTarget("https://alerts.example/hook", "secret"));
    try {
      channel.deliver(AlertEvent.failure("herdr", NOW, "tunnel-start"));
    } catch (IOException expected) {
      return;
    } catch (Exception other) {
      throw new AssertionError("expected IOException but was " + other, other);
    }
    throw new AssertionError("non-2xx webhook response must fail the channel");
  }

  private static WebhookDelivery delivery(WebhookTransport transport) {
    return new WebhookDelivery(
        transport,
        new WebhookTargetGuard(host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")}),
        new WebhookRetryPolicy(1, 1, 1),
        Thread::sleep);
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }
}
