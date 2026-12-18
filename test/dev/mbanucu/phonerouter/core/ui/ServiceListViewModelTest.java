package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.List;
import java.util.Optional;

/** JVM tests for the Android-free service list view model. */
public final class ServiceListViewModelTest {
  private static final long EXPIRES_AT = 1_700_000_000_000L;

  public static void main(String[] args) {
    emptySnapshotShowsEmptyState();
    rendersNameEndpointGenerationHealthAndShortcutMode();
    rendersCountdownFromCurrentTime();
    expiredEndpointShowsExpired();
    routeWithoutEndpointShowsEmptyValues();
    hidesGadgetIdentityAndTokens();
    replaceRefreshesRenderedRows();
    System.out.println("PASS ServiceListViewModelTest");
  }

  private static void emptySnapshotShowsEmptyState() {
    ServiceListViewModel viewModel = new ServiceListViewModel();

    ServiceListView view = viewModel.view(EXPIRES_AT);

    assertEquals(true, view.empty());
    assertEquals("No services yet", view.text());
  }

  private static void rendersNameEndpointGenerationHealthAndShortcutMode() {
    ServiceListViewModel viewModel = new ServiceListViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(
                entry(
                    "herdr",
                    Optional.of(endpoint("herdr", EndpointHealth.UNHEALTHY, 3)),
                    ShortcutMode.NEVER))));

    ServiceListView view = viewModel.view(EXPIRES_AT - 12_000L);

    assertEquals(false, view.empty());
    assertEquals(
        String.join(
            "\n",
            "herdr",
            "endpoint: https://one.trycloudflare.com",
            "generation: 3",
            "countdown: 12s",
            "health: unhealthy",
            "shortcutMode: never"),
        view.text());
  }

  private static void rendersCountdownFromCurrentTime() {
    ServiceListViewModel viewModel = new ServiceListViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(
                entry(
                    "herdr",
                    Optional.of(endpoint("herdr", EndpointHealth.HEALTHY, 1)),
                    ShortcutMode.AUTO))));

    assertContains("countdown: 2m 5s", viewModel.view(EXPIRES_AT - 125_000L).text());
    assertContains("countdown: 1h 2m 5s", viewModel.view(EXPIRES_AT - 3_725_000L).text());
    assertContains("countdown: 1s", viewModel.view(EXPIRES_AT - 1L).text());
  }

  private static void expiredEndpointShowsExpired() {
    ServiceListViewModel viewModel = new ServiceListViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(
                entry(
                    "herdr",
                    Optional.of(endpoint("herdr", EndpointHealth.UNKNOWN, 1)),
                    ShortcutMode.AUTO))));

    assertContains("countdown: expired", viewModel.view(EXPIRES_AT).text());
    assertContains("countdown: expired", viewModel.view(EXPIRES_AT + 1L).text());
    assertContains("health: unknown", viewModel.view(EXPIRES_AT).text());
  }

  private static void routeWithoutEndpointShowsEmptyValues() {
    ServiceListViewModel viewModel = new ServiceListViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(entry("paused", Optional.empty(), ShortcutMode.LOCAL_ONLY))));

    assertEquals(
        String.join(
            "\n",
            "paused",
            "endpoint: none",
            "generation: none",
            "countdown: none",
            "health: unknown",
            "shortcutMode: local-only"),
        viewModel.view(EXPIRES_AT).text());
  }

  private static void hidesGadgetIdentityAndTokens() {
    ServiceListViewModel viewModel = new ServiceListViewModel();
    Endpoint secretEndpoint =
        new Endpoint(
            "herdr",
            "gadget-secret-token",
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelOwner.SUPERVISED,
            "https://one.trycloudflare.com",
            1,
            1_000L,
            EXPIRES_AT,
            EndpointHealth.HEALTHY,
            EXPIRES_AT,
            Optional.empty(),
            List.of());
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(entry("herdr", Optional.of(secretEndpoint), ShortcutMode.AUTO))));

    String text = viewModel.view(EXPIRES_AT - 1_000L).text();

    assertNotContains(text, "gadget-secret-token");
    assertNotContains(text.toLowerCase(), "token");
  }

  private static void replaceRefreshesRenderedRows() {
    ServiceListViewModel viewModel = new ServiceListViewModel();
    viewModel.replace(
        new ServiceListSnapshot(List.of(entry("first", Optional.empty(), ShortcutMode.AUTO))));
    assertEquals(true, viewModel.view(EXPIRES_AT).text().startsWith("first\n"));

    viewModel.replace(
        new ServiceListSnapshot(
            List.of(
                entry("second", Optional.empty(), ShortcutMode.AUTO),
                entry("alpha", Optional.empty(), ShortcutMode.AUTO))));

    String text = viewModel.view(EXPIRES_AT).text();
    assertEquals(true, text.startsWith("alpha\n"));
    assertContains("second", text);

    viewModel.replace(ServiceListSnapshot.empty());
    assertEquals(true, viewModel.view(EXPIRES_AT).empty());
  }

  private static ServiceListEntry entry(
      String name, Optional<Endpoint> endpoint, ShortcutMode shortcutMode) {
    return new ServiceListEntry(name, endpoint, shortcutMode);
  }

  private static Endpoint endpoint(String service, EndpointHealth health, long generation) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://one.trycloudflare.com",
        generation,
        1_000L,
        EXPIRES_AT,
        health,
        EXPIRES_AT,
        Optional.empty(),
        List.of());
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
