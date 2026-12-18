package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the Android-free Status screen view model. */
public final class StatusViewModelTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long FUTURE = NOW + 60_000L;
  private static final long PAST = NOW - 1_000L;

  public static void main(String[] args) {
    runningDirectoryShowsHealthDomainAndRoutes();
    stoppedDirectoryShowsUnavailableHealthAndAttention();
    killSwitchEngagedExplainsStoppedDirectory();
    missingDomainShowsNotConfigured();
    unhealthyExpiredAndMissingRoutesNeedAttention();
    zeroServicesShowsZeroHealthyRoutes();
    rejectsBlankListenAddressAndNegativeClock();
    System.out.println("PASS StatusViewModelTest");
  }

  private static void runningDirectoryShowsHealthDomainAndRoutes() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("t-shift-selected-stingly.ngrok-free.dev", "127.0.0.1:8787");

    StatusView view =
        viewModel.view(
            snapshot(
                true,
                false,
                List.of(
                    service(
                        "herdr", Optional.of(endpoint("herdr", EndpointHealth.HEALTHY, FUTURE))),
                    service(
                        "files", Optional.of(endpoint("files", EndpointHealth.HEALTHY, FUTURE))))),
            NOW);

    assertEquals(true, view.running());
    assertEquals(false, view.killSwitchEngaged());
    assertEquals("Directory running", view.headline());
    assertEquals("Domain: t-shift-selected-stingly.ngrok-free.dev", view.domainLine());
    assertEquals("Listening: 127.0.0.1:8787 \u00b7 /_health ok", view.listenLine());
    assertEquals("Routes healthy: 2 / 2", view.routesLine());
    assertEquals("", view.attentionText());
  }

  private static void stoppedDirectoryShowsUnavailableHealthAndAttention() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("", "127.0.0.1:8787");

    StatusView view = viewModel.view(snapshot(false, false, List.of()), NOW);

    assertEquals(false, view.running());
    assertEquals("Directory stopped", view.headline());
    assertEquals("Listening: 127.0.0.1:8787 \u00b7 /_health unavailable", view.listenLine());
    assertEquals("Routes healthy: 0 / 0", view.routesLine());
    assertContains("Directory is stopped", view.attentionText());
  }

  private static void killSwitchEngagedExplainsStoppedDirectory() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("router.example.test", "127.0.0.1:8787");

    StatusView view = viewModel.view(snapshot(false, true, List.of()), NOW);

    assertEquals(true, view.killSwitchEngaged());
    assertEquals("Directory stopped", view.headline());
    assertContains("Kill switch is engaged", view.attentionText());
  }

  private static void missingDomainShowsNotConfigured() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("  ", "127.0.0.1:8787");

    StatusView view = viewModel.view(snapshot(true, false, List.of()), NOW);

    assertEquals("Domain: not configured", view.domainLine());
  }

  private static void unhealthyExpiredAndMissingRoutesNeedAttention() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("router.example.test", "127.0.0.1:8787");

    StatusView view =
        viewModel.view(
            snapshot(
                true,
                false,
                List.of(
                    service(
                        "herdr", Optional.of(endpoint("herdr", EndpointHealth.HEALTHY, FUTURE))),
                    service(
                        "files", Optional.of(endpoint("files", EndpointHealth.UNHEALTHY, FUTURE))),
                    service("stale", Optional.of(endpoint("stale", EndpointHealth.HEALTHY, PAST))),
                    service("paused", Optional.empty()))),
            NOW);

    assertEquals("Routes healthy: 1 / 4", view.routesLine());
    assertContains("files (unhealthy)", view.attentionText());
    assertContains("stale (expired)", view.attentionText());
    assertContains("paused (no endpoint)", view.attentionText());
    assertNotContains(view.attentionText(), "herdr");
  }

  private static void zeroServicesShowsZeroHealthyRoutes() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("router.example.test", "127.0.0.1:8787");

    StatusView view = viewModel.view(snapshot(true, false, List.of()), NOW);

    assertEquals("Routes healthy: 0 / 0", view.routesLine());
    assertEquals("", view.attentionText());
  }

  private static void rejectsBlankListenAddressAndNegativeClock() {
    StatusViewModel viewModel = new StatusViewModel();
    assertThrows(IllegalArgumentException.class, () -> viewModel.setDirectory("", " "));
    assertThrows(NullPointerException.class, () -> viewModel.setDirectory(null, "127.0.0.1:8787"));
    assertThrows(
        IllegalArgumentException.class,
        () -> viewModel.view(snapshot(true, false, List.of()), -1L));
    assertThrows(NullPointerException.class, () -> viewModel.view(null, NOW));
  }

  private static AppStateSnapshot snapshot(
      boolean running, boolean killSwitchEngaged, List<ServiceListEntry> entries) {
    return new AppStateSnapshot(
        running,
        killSwitchEngaged,
        false,
        new ServiceListSnapshot(entries),
        ProviderQuotaSnapshot.empty(),
        NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN),
        new TokenManagementView("", Optional.empty(), Optional.empty()),
        List.of(),
        List.of(),
        List.of(),
        Map.of(),
        0);
  }

  private static ServiceListEntry service(String name, Optional<Endpoint> endpoint) {
    return new ServiceListEntry(name, endpoint, ShortcutMode.AUTO);
  }

  private static Endpoint endpoint(String service, EndpointHealth health, long expiresAt) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://" + service + ".trycloudflare.com",
        1,
        1_000L,
        expiresAt,
        health,
        expiresAt,
        Optional.empty(),
        List.of());
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
