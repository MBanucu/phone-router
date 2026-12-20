package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.state.AppChange;
import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.state.ChangeActor;
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/** JVM tests for the Android-free Status screen view model. */
public final class StatusViewModelTest {
  private static final long NOW = Instant.parse("2026-12-18T20:11:00Z").toEpochMilli();
  private static final long FUTURE = NOW + 60_000L;
  private static final long PAST = NOW - 1_000L;

  public static void main(String[] args) {
    runningDirectoryShowsHealthDomainAndRoutes();
    stoppedDirectoryShowsUnavailableHealthAndAttention();
    killSwitchEngagedExplainsStoppedDirectory();
    missingDomainShowsNotConfigured();
    emptyStateShowsMissingDomainRoutesAndTokenTiles();
    attentionTargetsMapToDestinationScreens();
    unhealthyExpiredAndMissingRoutesNeedAttention();
    zeroServicesShowsZeroHealthyRoutes();
    routesToneAndCtaReflectHealth();
    attentionItemsCarrySinceCauseAndRouteTarget();
    degradedProviderGetsOwnAttentionTile();
    syncedLabelNamesLastChangeActorAndLocalTime();
    rejectsBlankListenAddressAndNegativeClock();
    rejectsInvalidAttentionItemTargets();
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
    assertEquals(false, view.domainConfigured());
  }

  private static void emptyStateShowsMissingDomainRoutesAndTokenTiles() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("", "127.0.0.1:8787");
    AppStateSnapshot snapshot =
        snapshot(true, false, List.of(), List.of(), ProviderQuotaSnapshot.empty(), localNoToken());

    StatusView view = viewModel.view(snapshot, NOW, ZoneOffset.UTC);

    assertEquals(3, view.attentionItems().size());
    assertContains("Domain not configured", view.attentionText());
    assertContains("No routes yet", view.attentionText());
    assertContains("Ngrok token not configured", view.attentionText());
    assertEquals(StatusAttentionTarget.SETTINGS_DOMAIN, view.attentionItems().get(0).target());
    assertEquals(StatusAttentionTarget.CREATE_ROUTE, view.attentionItems().get(1).target());
    assertEquals(StatusAttentionTarget.SETTINGS_NGROK, view.attentionItems().get(2).target());
    assertEquals(
        Optional.of(SettingsNavigation.Page.DOMAIN),
        view.attentionItems().get(0).target().settingsPage());
    assertEquals(
        Optional.of(SettingsNavigation.Page.NGROK),
        view.attentionItems().get(2).target().settingsPage());
  }

  private static void attentionTargetsMapToDestinationScreens() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("router.example.test", "127.0.0.1:8787");
    AppStateSnapshot snapshot =
        snapshot(
            true,
            false,
            List.of(
                service("herdr", Optional.of(endpoint("herdr", EndpointHealth.HEALTHY, FUTURE)))),
            List.of(),
            ProviderQuotaSnapshot.empty(),
            localNoToken());

    StatusView view = viewModel.view(snapshot, NOW, ZoneOffset.UTC);

    assertEquals(1, view.attentionItems().size());
    assertEquals(StatusAttentionTarget.SETTINGS_NGROK, view.attentionItems().get(0).target());
    assertEquals(
        true,
        new StatusAttentionItem(
                Optional.empty(),
                Optional.empty(),
                StatusAttentionTarget.SETTINGS_DANGER,
                "Kill switch is engaged",
                "")
            .target()
            .equals(StatusAttentionTarget.SETTINGS_DANGER));
    assertEquals(
        Optional.of(SettingsNavigation.Page.DANGER),
        StatusAttentionTarget.SETTINGS_DANGER.settingsPage());
    assertEquals(Optional.empty(), StatusAttentionTarget.CREATE_ROUTE.settingsPage());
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
    assertEquals(RouteHealthTone.EMPTY, view.routesTone());
    assertContains("No routes yet", view.routesCta());
    assertContains("Add route", view.routesCta());
    assertContains("No routes yet", view.attentionText());
  }

  private static void routesToneAndCtaReflectHealth() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("router.example.test", "127.0.0.1:8787");

    StatusView allHealthy =
        viewModel.view(
            snapshot(
                true,
                false,
                List.of(
                    service("a", Optional.of(endpoint("a", EndpointHealth.HEALTHY, FUTURE))),
                    service("b", Optional.of(endpoint("b", EndpointHealth.HEALTHY, FUTURE))))),
            NOW,
            ZoneOffset.UTC);
    assertEquals(RouteHealthTone.HEALTHY, allHealthy.routesTone());
    assertEquals("", allHealthy.routesCta());

    StatusView partial =
        viewModel.view(
            snapshot(
                true,
                false,
                List.of(
                    service("a", Optional.of(endpoint("a", EndpointHealth.HEALTHY, FUTURE))),
                    service("b", Optional.of(endpoint("b", EndpointHealth.UNHEALTHY, FUTURE))))),
            NOW,
            ZoneOffset.UTC);
    assertEquals(RouteHealthTone.WARNING, partial.routesTone());
    assertContains("Needs attention", partial.routesCta());

    StatusView noneHealthy =
        viewModel.view(
            snapshot(
                true,
                false,
                List.of(
                    service("a", Optional.of(endpoint("a", EndpointHealth.UNHEALTHY, FUTURE))),
                    service("b", Optional.of(endpoint("b", EndpointHealth.UNKNOWN, FUTURE))))),
            NOW,
            ZoneOffset.UTC);
    assertEquals(RouteHealthTone.CRITICAL, noneHealthy.routesTone());
    assertContains("Needs attention", noneHealthy.routesCta());
  }

  private static void attentionItemsCarrySinceCauseAndRouteTarget() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("router.example.test", "127.0.0.1:8787");
    long issuedAt = NOW - 3L * 60L * 1_000L;
    long lastSeen = NOW - 5L * 60L * 1_000L;
    Endpoint unhealthy =
        endpoint("files", "laptop-agent", EndpointHealth.UNHEALTHY, issuedAt, FUTURE);
    AppStateSnapshot snapshot =
        snapshot(
            true,
            false,
            List.of(service("files", Optional.of(unhealthy)), service("herdr", Optional.empty())),
            List.of(new GadgetPresence("laptop-agent", false, OptionalLong.of(lastSeen))));

    StatusView view = viewModel.view(snapshot, NOW, ZoneOffset.UTC);

    assertEquals(2, view.attentionItems().size());
    assertEquals(Optional.of("files"), view.primaryAttentionRoute());
    assertContains("files (unhealthy)", view.attentionText());
    assertContains("since 20:08 (3m ago)", view.attentionText());
    assertContains("likely cause: agent disconnected", view.attentionText());
    assertContains("herdr (no endpoint)", view.attentionText());
    assertContains("since 20:06 (5m ago)", view.attentionText());
    assertContains("laptop-agent", view.attentionText());
    assertEquals(Optional.of("files"), view.attentionItems().get(0).routeName());
    assertEquals(Optional.empty(), view.attentionItems().get(0).providerName());
    assertEquals("files (unhealthy)", view.attentionItems().get(0).title());
    assertContains("since 20:08 (3m ago)", view.attentionItems().get(0).detail());
    assertContains("likely cause: agent disconnected", view.attentionItems().get(0).detail());
    assertEquals(true, view.attentionItems().get(0).targetsRoute());
    assertEquals(false, view.attentionItems().get(0).targetsProvider());
  }

  private static void degradedProviderGetsOwnAttentionTile() {
    StatusViewModel viewModel = new StatusViewModel();
    viewModel.setDirectory("router.example.test", "127.0.0.1:8787");
    ProviderQuotaSnapshot quota =
        new ProviderQuotaSnapshot(
            List.of(
                new ProviderQuotaEntry(
                    "cloudflare-quick", 2, Optional.empty(), EndpointHealth.UNHEALTHY)));
    AppStateSnapshot snapshot =
        snapshot(
            true,
            false,
            List.of(
                service("herdr", Optional.of(endpoint("herdr", EndpointHealth.HEALTHY, FUTURE)))),
            List.of(),
            quota);

    StatusView view = viewModel.view(snapshot, NOW, ZoneOffset.UTC);

    assertEquals(1, view.attentionItems().size());
    StatusAttentionItem item = view.attentionItems().get(0);
    assertEquals(Optional.empty(), item.routeName());
    assertEquals(Optional.of("cloudflare-quick"), item.providerName());
    assertEquals("cloudflare-quick (provider unhealthy)", item.title());
    assertContains("likely cause: provider reports unhealthy", item.detail());
    assertEquals(true, item.targetsProvider());
    assertEquals(false, item.targetsRoute());
    assertEquals(Optional.empty(), view.primaryAttentionRoute());
    assertContains("cloudflare-quick (provider unhealthy)", view.attentionText());
  }

  private static void syncedLabelNamesLastChangeActorAndLocalTime() {
    StatusViewModel viewModel = new StatusViewModel();
    assertEquals(
        "synced \u00b7 no changes yet",
        viewModel.syncedLabel(snapshot(true, false, List.of()), NOW, ZoneOffset.UTC));

    AppChange change =
        new AppChange(
            1,
            NOW - 2L * 60L * 1_000L,
            ChangeActor.ADB,
            AppScreen.STATUS,
            "start",
            "directory started");
    AppStateSnapshot withChange =
        new AppStateSnapshot(
            true,
            false,
            false,
            ServiceListSnapshot.empty(),
            ProviderQuotaSnapshot.empty(),
            NgrokQuotaMeter.local(
                NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN),
            new TokenManagementView("", Optional.empty(), Optional.empty()),
            List.of(),
            List.of(),
            List.of(change),
            Map.of(),
            1,
            NetworkGraph.empty());
    assertEquals("synced \u00b7 adb 20:09", viewModel.syncedLabel(withChange, NOW, ZoneOffset.UTC));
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

  private static void rejectsInvalidAttentionItemTargets() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new StatusAttentionItem(Optional.of(" "), Optional.empty(), "title", "detail"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new StatusAttentionItem(Optional.empty(), Optional.of(" "), "title", "detail"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new StatusAttentionItem(
                Optional.of("route"), Optional.of("provider"), "title", "detail"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new StatusAttentionItem(Optional.empty(), Optional.empty(), " ", "detail"));
    assertThrows(
        NullPointerException.class,
        () -> new StatusAttentionItem(Optional.empty(), Optional.empty(), "title", null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new StatusAttentionItem(
                Optional.empty(),
                Optional.empty(),
                StatusAttentionTarget.ROUTE,
                "title",
                "detail"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new StatusAttentionItem(
                Optional.empty(),
                Optional.empty(),
                StatusAttentionTarget.PROVIDER,
                "title",
                "detail"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new StatusAttentionItem(
                Optional.of("route"),
                Optional.empty(),
                StatusAttentionTarget.CREATE_ROUTE,
                "title",
                "detail"));
    StatusAttentionItem plain =
        new StatusAttentionItem(Optional.empty(), Optional.empty(), "Stopped", "");
    assertEquals("Stopped", plain.text());
    assertEquals(false, plain.targetsRoute());
    assertEquals(false, plain.targetsProvider());
  }

  private static AppStateSnapshot snapshot(
      boolean running, boolean killSwitchEngaged, List<ServiceListEntry> entries) {
    return snapshot(running, killSwitchEngaged, entries, List.of());
  }

  private static AppStateSnapshot snapshot(
      boolean running,
      boolean killSwitchEngaged,
      List<ServiceListEntry> entries,
      List<GadgetPresence> presence) {
    return snapshot(running, killSwitchEngaged, entries, presence, ProviderQuotaSnapshot.empty());
  }

  private static AppStateSnapshot snapshot(
      boolean running,
      boolean killSwitchEngaged,
      List<ServiceListEntry> entries,
      List<GadgetPresence> presence,
      ProviderQuotaSnapshot quota) {
    return snapshot(running, killSwitchEngaged, entries, presence, quota, configuredMeter());
  }

  private static AppStateSnapshot snapshot(
      boolean running,
      boolean killSwitchEngaged,
      List<ServiceListEntry> entries,
      List<GadgetPresence> presence,
      ProviderQuotaSnapshot quota,
      NgrokQuotaMeter meter) {
    return new AppStateSnapshot(
        running,
        killSwitchEngaged,
        false,
        new ServiceListSnapshot(entries),
        quota,
        meter,
        new TokenManagementView("", Optional.empty(), Optional.empty()),
        List.of(),
        presence,
        List.of(),
        Map.of(),
        0,
        NetworkGraph.empty());
  }

  private static NgrokQuotaMeter configuredMeter() {
    NgrokAccountUsage usage = new NgrokAccountUsage(0L, 20_000L, 0L, 1_073_741_824L, 0L, 5_000L);
    return NgrokQuotaMeter.account(usage, NOW, NgrokQuotaMeter.Source.SCOPED_PAT);
  }

  private static NgrokQuotaMeter localNoToken() {
    return NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
  }

  private static ServiceListEntry service(String name, Optional<Endpoint> endpoint) {
    return new ServiceListEntry(name, endpoint, ShortcutMode.AUTO);
  }

  private static Endpoint endpoint(String service, EndpointHealth health, long expiresAt) {
    return endpoint(service, "laptop-agent", health, 1_000L, expiresAt);
  }

  private static Endpoint endpoint(
      String service, String gadget, EndpointHealth health, long issuedAt, long expiresAt) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://" + service + ".trycloudflare.com",
        1,
        issuedAt,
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
