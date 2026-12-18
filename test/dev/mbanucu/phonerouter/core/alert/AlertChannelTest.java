package dev.mbanucu.phonerouter.core.alert;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.webhook.WebhookDelivery;
import dev.mbanucu.phonerouter.core.webhook.WebhookResult;
import dev.mbanucu.phonerouter.core.webhook.WebhookRetryPolicy;
import dev.mbanucu.phonerouter.core.webhook.WebhookTargetGuard;
import dev.mbanucu.phonerouter.core.webhook.WebhookTransport;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** JVM tests for the AlertChannel SPI, built-in channels, routing and alert limits. */
public final class AlertChannelTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    registryListsBuiltInChannelsAndFailClosedStubs();
    alertFiredOnFailureThroughSelectedChannel();
    alertsDeduplicateAndRespectRateLimits();
    payloadOmitsSecretsAndPrivateAddresses();
    selectorFallsBackWhenUnavailableOrDeliveryFails();
    strategyRoundTripsJsonAndValidates();
    System.out.println("PASS AlertChannelTest");
  }

  private static void registryListsBuiltInChannelsAndFailClosedStubs() throws Exception {
    AlertChannelRegistry registry = BuiltInAlertChannels.registry();

    assertEquals(
        List.of(
            AlertChannelKind.ANDROID_NOTIFICATION,
            AlertChannelKind.EMAIL,
            AlertChannelKind.LOG_ONLY,
            AlertChannelKind.NTFY,
            AlertChannelKind.WEBHOOK),
        registry.channels().stream().map(AlertChannel::kind).toList());
    String table = registry.capabilityTable();
    assertContains(table, "| android-notification | no |");
    assertContains(table, "| email | no |");
    assertContains(table, "| log-only | yes |");
    assertContains(table, "| ntfy | no |");
    assertContains(table, "| webhook | no |");
    assertTrue(!registry.require(AlertChannelKind.EMAIL).capabilities().available(), "email stub");
    assertTrue(!registry.require(AlertChannelKind.NTFY).capabilities().available(), "ntfy stub");
    assertTrue(registry.require(AlertChannelKind.LOG_ONLY).capabilities().available(), "log-only");

    AlertEvent event = AlertEvent.failure("herdr", NOW, "tunnel-start");
    assertThrows(
        IllegalStateException.class, () -> registry.require(AlertChannelKind.EMAIL).deliver(event));
    assertThrows(
        IllegalStateException.class, () -> registry.require(AlertChannelKind.NTFY).deliver(event));
  }

  private static void alertFiredOnFailureThroughSelectedChannel() throws Exception {
    List<AlertEvent> received = new ArrayList<>();
    AlertChannelRegistry registry = new AlertChannelRegistry();
    registry.register(fakeChannel(AlertChannelKind.LOG_ONLY, true, received::add));
    AlertService service =
        new AlertService(registry, routeAll(AlertChannelKind.LOG_ONLY), () -> NOW, Runnable::run);

    AlertFireResult result = service.fire(AlertEvent.failure("herdr", NOW, "tunnel-start"));

    assertTrue(result.accepted(), "failure alert must be accepted");
    assertEquals(1, received.size());
    assertEquals(AlertType.FAILURE, received.get(0).type());
    assertEquals(AlertSeverity.WARNING, received.get(0).severity());
    assertEquals("herdr", received.get(0).service());
    assertEquals("tunnel-start", received.get(0).reason());
  }

  private static void alertsDeduplicateAndRespectRateLimits() {
    List<AlertEvent> received = new ArrayList<>();
    AlertChannelRegistry registry = new AlertChannelRegistry();
    registry.register(fakeChannel(AlertChannelKind.LOG_ONLY, true, received::add));
    AtomicLong clock = new AtomicLong(NOW);
    AlertStrategy strategy =
        new AlertStrategy(
            Map.of(
                AlertSeverity.INFO, List.of(AlertChannelKind.LOG_ONLY),
                AlertSeverity.WARNING, List.of(AlertChannelKind.LOG_ONLY),
                AlertSeverity.CRITICAL, List.of(AlertChannelKind.LOG_ONLY)),
            60_000L,
            60_000L,
            2);
    AlertService service = new AlertService(registry, strategy, clock::get, Runnable::run);

    AlertFireResult first =
        service.fire(AlertEvent.failure("herdr", clock.get(), "tunnel-start"));
    AlertFireResult duplicate =
        service.fire(AlertEvent.failure("herdr", clock.get(), "tunnel-start"));
    assertTrue(first.accepted(), "first alert is delivered");
    assertTrue(!duplicate.accepted(), "duplicate alert is suppressed");
    assertContains(duplicate.reason(), "duplicate");
    assertEquals(1, received.size());

    clock.set(NOW + 1_000L);
    AlertFireResult second =
        service.fire(AlertEvent.failure("herdr", clock.get(), "tunnel-failover"));
    assertTrue(second.accepted(), "distinct reason inside rate window is delivered");
    assertEquals(2, received.size());

    clock.set(NOW + 2_000L);
    AlertFireResult limited = service.fire(AlertEvent.rotation("herdr", clock.get(), "rotation"));
    assertTrue(!limited.accepted(), "per-service rate limit must suppress excess alerts");
    assertContains(limited.reason(), "rate limit");
    assertEquals(2, received.size());

    clock.set(NOW + 61_000L);
    AlertFireResult afterWindow =
        service.fire(AlertEvent.leak("herdr", clock.get(), "handover-leak"));
    assertTrue(afterWindow.accepted(), "alerts resume after the rate window");
    assertEquals(3, received.size());

    AlertFireResult otherService =
        service.fire(AlertEvent.failure("mail", clock.get(), "tunnel-start"));
    assertTrue(otherService.accepted(), "rate limit is scoped per service");
    assertEquals(4, received.size());
  }

  private static void payloadOmitsSecretsAndPrivateAddresses() throws Exception {
    AlertEvent failure = AlertEvent.failure("herdr", NOW, "tunnel-start");
    String payload = failure.toJson();
    JsonObject parsed = JsonObject.parse(payload);
    assertEquals("failure", parsed.requireString("type"));
    assertEquals("warning", parsed.requireString("severity"));
    assertEquals("herdr", parsed.requireString("service"));
    assertEquals("tunnel-start", parsed.requireString("reason"));
    assertNotContains(payload, "10.0.0.5");
    assertNotContains(payload, "192.168.");
    assertNotContains(payload, "secret");
    assertThrows(
        IllegalArgumentException.class,
        () -> AlertEvent.failure("herdr", NOW, "http://10.0.0.5:7681"));
    assertThrows(
        IllegalArgumentException.class,
        () -> AlertEvent.failure("herdr", NOW, "token=abc123"));
    assertThrows(
        IllegalArgumentException.class,
        () -> AlertEvent.failure("herdr", NOW, "Bearer secret-value"));

    AtomicReference<String> delivered = new AtomicReference<>();
    WebhookTransport transport =
        (url, secret, eventJson) -> {
          delivered.set(eventJson);
          return new WebhookResult(200);
        };
    WebhookDelivery delivery =
        new WebhookDelivery(
            transport,
            new WebhookTargetGuard(
                host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")}),
            new WebhookRetryPolicy(1, 1, 1),
            Thread::sleep);
    WebhookAlertChannel webhook =
        new WebhookAlertChannel(
            delivery, new AlertWebhookTarget("https://alerts.example/hook", "super-secret"));
    AlertChannelRegistry registry = new AlertChannelRegistry();
    registry.register(webhook);
    AlertStrategy strategy =
        new AlertStrategy(
            Map.of(
                AlertSeverity.INFO, List.of(AlertChannelKind.WEBHOOK),
                AlertSeverity.WARNING, List.of(AlertChannelKind.WEBHOOK),
                AlertSeverity.CRITICAL, List.of(AlertChannelKind.WEBHOOK)),
            0L,
            60_000L,
            10);
    AlertService service = new AlertService(registry, strategy, () -> NOW, Runnable::run);

    service.fire(failure);

    String webhookPayload = delivered.get();
    assertContains(webhookPayload, "\"type\":\"failure\"");
    assertContains(webhookPayload, "\"reason\":\"tunnel-start\"");
    assertNotContains(webhookPayload, "super-secret");
    assertNotContains(webhookPayload, "10.0.0.5");
    assertNotContains(webhookPayload, "192.168.");
    assertNotContains(webhookPayload, "http://");
    assertNotContains(webhookPayload, "https://");
  }

  private static void selectorFallsBackWhenUnavailableOrDeliveryFails() throws Exception {
    List<AlertEvent> received = new ArrayList<>();
    AlertChannelRegistry registry = new AlertChannelRegistry();
    registry.register(new EmailAlertChannel());
    registry.register(new NtfyAlertChannel());
    registry.register(
        new FakeChannel(AlertChannelKind.WEBHOOK) {
          @Override
          public void deliver(AlertEvent event) throws IOException {
            throw new IOException("receiver down");
          }
        });
    registry.register(fakeChannel(AlertChannelKind.LOG_ONLY, true, received::add));
    AlertStrategy strategy =
        new AlertStrategy(
            Map.of(
                AlertSeverity.INFO, List.of(AlertChannelKind.LOG_ONLY),
                AlertSeverity.WARNING,
                    List.of(
                        AlertChannelKind.EMAIL,
                        AlertChannelKind.NTFY,
                        AlertChannelKind.WEBHOOK,
                        AlertChannelKind.LOG_ONLY),
                AlertSeverity.CRITICAL, List.of(AlertChannelKind.EMAIL)),
            0L,
            60_000L,
            10);
    AlertService service = new AlertService(registry, strategy, () -> NOW, Runnable::run);

    AlertSelection selection =
        new AlertChannelSelector(registry)
            .select(strategy, AlertEvent.failure("herdr", NOW, "tunnel-start"));
    assertEquals(
        Optional.of(AlertChannelKind.WEBHOOK),
        selection.chosen().map(AlertChannel::kind));
    assertContains(selection.reason(), "selected webhook");
    assertContains(selection.reason(), "email (unavailable)");
    assertContains(selection.reason(), "ntfy (unavailable)");

    AlertFireResult fallback = service.fire(AlertEvent.failure("herdr", NOW, "tunnel-start"));
    assertTrue(fallback.accepted(), "delivery failure falls back to the next channel");
    assertEquals(1, received.size());
    assertEquals("herdr", received.get(0).service());

    AlertFireResult noChannel = service.fire(AlertEvent.leak("herdr", NOW, "handover-leak"));
    assertTrue(!noChannel.accepted(), "only-unavailable route fails closed");
    assertContains(noChannel.reason(), "no viable");
    assertEquals(1, received.size());
  }

  private static void strategyRoundTripsJsonAndValidates() {
    AlertStrategy defaults = AlertStrategy.defaults();
    assertEquals(
        List.of(
            AlertChannelKind.ANDROID_NOTIFICATION,
            AlertChannelKind.WEBHOOK,
            AlertChannelKind.LOG_ONLY),
        defaults.route(AlertSeverity.CRITICAL));
    assertEquals(defaults, AlertStrategy.fromJson(defaults.toJson()));
    assertEquals(1, AlertChannelKind.ANDROID_NOTIFICATION.wireValue().length() > 0 ? 1 : 0);
    assertEquals(AlertChannelKind.LOG_ONLY, AlertChannelKind.fromWire("log-only"));
    assertThrows(IllegalArgumentException.class, () -> AlertChannelKind.fromWire("pager"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AlertStrategy(Map.of(), 0L, 1_000L, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AlertStrategy(routeMap(AlertChannelKind.LOG_ONLY), -1L, 1_000L, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AlertStrategy(routeMap(AlertChannelKind.LOG_ONLY), 0L, 0L, 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AlertStrategy(routeMap(AlertChannelKind.LOG_ONLY), 0L, 1_000L, 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AlertStrategy(
            Map.of(AlertSeverity.INFO, List.of(AlertChannelKind.LOG_ONLY)), 0L, 1_000L, 1));
  }

  private static AlertStrategy routeAll(AlertChannelKind kind) {
    return new AlertStrategy(routeMap(kind), 0L, 60_000L, 10);
  }

  private static Map<AlertSeverity, List<AlertChannelKind>> routeMap(AlertChannelKind kind) {
    Map<AlertSeverity, List<AlertChannelKind>> routes = new EnumMap<>(AlertSeverity.class);
    for (AlertSeverity severity : AlertSeverity.values()) {
      routes.put(severity, List.of(kind));
    }
    return routes;
  }

  private static AlertChannel fakeChannel(
      AlertChannelKind kind, boolean available, java.util.function.Consumer<AlertEvent> sink) {
    return new FakeChannel(kind, available) {
      @Override
      public void deliver(AlertEvent event) {
        sink.accept(event);
      }
    };
  }

  private static class FakeChannel implements AlertChannel {
    private final AlertChannelKind kind;
    private final AlertChannelCapabilities capabilities;

    FakeChannel(AlertChannelKind kind) {
      this(kind, true);
    }

    FakeChannel(AlertChannelKind kind, boolean available) {
      this.kind = kind;
      this.capabilities = new AlertChannelCapabilities(available, "fake " + kind.wireValue());
    }

    @Override
    public AlertChannelKind kind() {
      return kind;
    }

    @Override
    public AlertChannelCapabilities capabilities() {
      return capabilities;
    }

    @Override
    public void deliver(AlertEvent event) throws IOException {}
  }

  @FunctionalInterface
  private interface ThrowingAction {
    void run() throws Exception;
  }

  private static <T extends RuntimeException> T assertThrows(
      Class<T> type, ThrowingAction action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    } catch (Exception error) {
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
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
