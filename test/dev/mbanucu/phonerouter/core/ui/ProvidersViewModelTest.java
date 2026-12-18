package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the Android-free Providers list/detail view model. */
public final class ProvidersViewModelTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long CREATED = NOW - 60_000L;
  private static final long FUTURE = NOW + 41 * 60_000L;
  private static final long ROTATE_AT = NOW + 5 * 60_000L;
  private static final long FETCHED_AT = Instant.parse("2026-12-18T19:42:00Z").toEpochMilli();

  public static void main(String[] args) {
    listShowsTilesWithPerProviderQuotaUsageAndNgrokControlPlane();
    degradedProviderExplainsPauseAndRecordsHealthHistoryTransitions();
    detailShowsOverviewQuotaServingRoutesHealthSelectionAndConfiguration();
    ngrokControlDetailShowsAccountQuotaMeterRowsAndScope();
    replaceRefreshesListAndDetailLive();
    rejectsInvalidInput();
    System.out.println("PASS ProvidersViewModelTest");
  }

  private static void listShowsTilesWithPerProviderQuotaUsageAndNgrokControlPlane() {
    ProviderQuotaSnapshot quota =
        new ProviderQuotaSnapshot(
            List.of(
                new ProviderQuotaEntry(
                    "pinggy",
                    1,
                    Optional.of(
                        capabilities(
                            Optional.of(Duration.ofMinutes(60)),
                            EnumSet.of(TunnelProtocol.HTTP, TunnelProtocol.TCP),
                            TunnelAuth.SSH_KEY,
                            "60 min free, screening page")),
                    EndpointHealth.HEALTHY),
                new ProviderQuotaEntry(
                    "cloudflare-quick",
                    0,
                    Optional.of(
                        capabilities(
                            Optional.empty(),
                            EnumSet.of(TunnelProtocol.HTTP),
                            TunnelAuth.NONE,
                            "no account, random trycloudflare.com name")),
                    EndpointHealth.UNHEALTHY),
                new ProviderQuotaEntry(
                    "bore", 1, Optional.empty(), EndpointHealth.UNKNOWN)));
    NgrokQuotaMeter meter =
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(1_000L, 500_000_000L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
    ProvidersViewModel viewModel = new ProvidersViewModel();
    viewModel.replace(snapshot(true, quota, ServiceListSnapshot.empty(), meter), NOW);

    ProviderListView view = viewModel.list();

    assertEquals(false, view.empty());
    assertEquals("4 providers", view.countLabel());
    ProviderListTile ngrok = tile(view.tiles(), "ngrok");
    assertEquals("ngrok", ngrok.title());
    assertEquals("control plane", ngrok.role());
    assertEquals(ProviderPoolState.ACTIVE, ngrok.state());
    assertContains("resolve + redirect", ngrok.summary());
    assertContains("Requests 1,000 / 20,000", ngrok.usage());
    assertContains("Bytes 500.0 MB / 1 GB", ngrok.usage());
    assertEquals(true, ngrok.hasQuotaMeter());
    assertEquals(500, ngrok.quotaPermille());

    ProviderListTile pinggy = tile(view.tiles(), "pinggy");
    assertEquals("Pinggy", pinggy.title());
    assertEquals(ProviderPoolState.ACTIVE, pinggy.state());
    assertContains("60 min", pinggy.summary());
    assertContains("HTTP + TCP", pinggy.summary());
    assertContains("SSH", pinggy.summary());
    assertContains("Active endpoints 1", pinggy.usage());
    assertContains("quota: unknown", pinggy.usage());
    assertEquals(false, pinggy.hasQuotaMeter());

    ProviderListTile cloudflare = tile(view.tiles(), "cloudflare-quick");
    assertEquals("Cloudflare Quick", cloudflare.title());
    assertEquals(ProviderPoolState.DEGRADED, cloudflare.state());
    assertEquals("degraded", cloudflare.state().label());

    ProviderListTile bore = tile(view.tiles(), "bore");
    assertEquals(ProviderPoolState.NOT_CONFIGURED, bore.state());
    assertContains("unregistered", bore.summary());
    assertContains("Active endpoints 1", bore.usage());
    assertContains("quota: unknown", bore.usage());
  }

  private static void degradedProviderExplainsPauseAndRecordsHealthHistoryTransitions() {
    ProvidersViewModel viewModel = new ProvidersViewModel();
    TunnelCapabilities caps =
        capabilities(
            Optional.empty(),
            EnumSet.of(TunnelProtocol.HTTP),
            TunnelAuth.NONE,
            "no account, random trycloudflare.com name");
    viewModel.replace(
        snapshot(
            true,
            new ProviderQuotaSnapshot(
                List.of(
                    new ProviderQuotaEntry(
                        "cloudflare-quick", 0, Optional.of(caps), EndpointHealth.UNKNOWN))),
            ServiceListSnapshot.empty(),
            localMeter()),
        NOW);

    ProviderQuotaSnapshot unhealthy =
        new ProviderQuotaSnapshot(
            List.of(
                new ProviderQuotaEntry(
                    "cloudflare-quick", 0, Optional.of(caps), EndpointHealth.UNHEALTHY)));
    viewModel.replace(snapshot(true, unhealthy, ServiceListSnapshot.empty(), localMeter()), NOW + 1_000L);
    ProviderDetailView degraded = viewModel.detail("cloudflare-quick").orElseThrow();
    assertEquals(ProviderPoolState.DEGRADED, degraded.state());
    assertContains("degraded", degraded.degradedNotice());
    assertContains("unhealthy", degraded.degradedNotice());
    assertContains("avoid", degraded.degradedNotice());
    assertEquals("paused until health recovers", row(degraded.healthSelection(), "Auto-selection"));
    assertEquals(1, degraded.healthHistory().size());
    assertEquals(EndpointHealth.UNHEALTHY, degraded.healthHistory().get(0).health());
    assertEquals(NOW + 1_000L, degraded.healthHistory().get(0).observedAt());

    ProviderQuotaSnapshot healthy =
        new ProviderQuotaSnapshot(
            List.of(
                new ProviderQuotaEntry(
                    "cloudflare-quick", 0, Optional.of(caps), EndpointHealth.HEALTHY)));
    viewModel.replace(snapshot(true, healthy, ServiceListSnapshot.empty(), localMeter()), NOW + 2_000L);
    ProviderDetailView recovered = viewModel.detail("cloudflare-quick").orElseThrow();
    assertEquals(ProviderPoolState.STANDBY, recovered.state());
    assertEquals("", recovered.degradedNotice());
    assertEquals(2, recovered.healthHistory().size());
    assertEquals(EndpointHealth.HEALTHY, recovered.healthHistory().get(0).health());
    assertEquals(EndpointHealth.UNHEALTHY, recovered.healthHistory().get(1).health());
    assertEquals("eligible", row(recovered.healthSelection(), "Auto-selection"));
  }

  private static void detailShowsOverviewQuotaServingRoutesHealthSelectionAndConfiguration() {
    Endpoint herdr =
        endpoint(
            "herdr",
            TunnelProvider.PINGGY,
            "https://a1b2.pinggy.link",
            3,
            EndpointHealth.HEALTHY);
    Endpoint local =
        endpoint(
            "files",
            TunnelProvider.PINGGY,
            "https://secret.pinggy.link",
            1,
            EndpointHealth.HEALTHY);
    ServiceListSnapshot services =
        new ServiceListSnapshot(
            List.of(
                new ServiceListEntry(
                    "files",
                    Optional.of(local),
                    ShortcutMode.LOCAL_ONLY,
                    Optional.of(route("files", TunnelProvider.PINGGY, ShortcutMode.LOCAL_ONLY))),
                new ServiceListEntry(
                    "herdr",
                    Optional.of(herdr),
                    ShortcutMode.AUTO,
                    Optional.of(route("herdr", TunnelProvider.PINGGY, ShortcutMode.AUTO))),
                new ServiceListEntry(
                    "docs",
                    Optional.empty(),
                    ShortcutMode.AUTO,
                    Optional.of(route("docs", TunnelProvider.PINGGY, ShortcutMode.AUTO)))));
    ProviderQuotaSnapshot quota =
        new ProviderQuotaSnapshot(
            List.of(
                new ProviderQuotaEntry(
                    "pinggy",
                    1,
                    Optional.of(
                        capabilities(
                            Optional.of(Duration.ofMinutes(60)),
                            EnumSet.of(TunnelProtocol.HTTP, TunnelProtocol.TCP),
                            TunnelAuth.SSH_KEY,
                            "60 min free, screening page")),
                    EndpointHealth.UNKNOWN)));
    ProvidersViewModel viewModel = new ProvidersViewModel();
    viewModel.replace(snapshot(true, quota, services, localMeter()), NOW);

    ProviderDetailView detail = viewModel.detail("pinggy").orElseThrow();

    assertEquals("Pinggy", detail.title());
    assertEquals(ProviderPoolState.ACTIVE, detail.state());
    assertContains("1 active", detail.subtitle());
    assertEquals("", detail.degradedNotice());
    assertEquals("Ephemeral tunnel", row(detail.overview(), "Role"));
    assertEquals("HTTP + TCP", row(detail.overview(), "Protocols"));
    assertContains("60 min", row(detail.overview(), "Endpoint lifetime"));
    assertEquals("SSH key", row(detail.overview(), "Account"));
    assertEquals("a1b2.pinggy.link", row(detail.overview(), "Hostname"));
    assertEquals("1", row(detail.quotaUsage(), "Active endpoints"));
    assertEquals("unknown", row(detail.quotaUsage(), "Quota"));
    assertEquals("60 min free, screening page", row(detail.quotaUsage(), "Quota notes"));
    assertEquals(false, detail.hasQuotaMeter());

    assertEquals(2, detail.serving().size());
    ProviderRouteView herdrView = routeView(detail.serving(), "herdr");
    assertContains("https://a1b2.pinggy.link", herdrView.summary());
    assertContains("gen 3", herdrView.summary());
    assertContains("healthy", herdrView.summary());
    ProviderRouteView localView = routeView(detail.serving(), "files");
    assertContains("local-only", localView.summary());
    assertNotContains(localView.summary(), "secret.pinggy.link");
    assertEquals("a1b2.pinggy.link", detail.lastHostname());

    assertEquals(3, detail.configuredRoutes().size());
    assertEquals(0, detail.healthHistory().size());
    assertEquals("unknown", row(detail.healthSelection(), "Current health"));
    assertEquals("eligible", row(detail.healthSelection(), "Auto-selection"));
    assertEquals("none observed", row(detail.healthSelection(), "Failure mode"));
    assertContains("docs", row(detail.configuration(), "Default for"));
    assertContains("herdr", row(detail.configuration(), "Default for"));
    assertEquals(List.of("docs", "files", "herdr"), detail.relatedServices());
  }

  private static void ngrokControlDetailShowsAccountQuotaMeterRowsAndScope() {
    NgrokAccountUsage usage =
        new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
    NgrokQuotaMeter meter =
        NgrokQuotaMeter.account(usage, FETCHED_AT, NgrokQuotaMeter.Source.SCOPED_PAT);
    ProvidersViewModel viewModel = new ProvidersViewModel();
    viewModel.replace(
        snapshot(
            true,
            new ProviderQuotaSnapshot(
                List.of(new ProviderQuotaEntry("pinggy", 0, Optional.empty()))),
            ServiceListSnapshot.empty(),
            meter),
        NOW);

    ProviderDetailView detail = viewModel.detail("ngrok").orElseThrow();

    assertEquals("ngrok", detail.title());
    assertEquals(ProviderPoolState.ACTIVE, detail.state());
    assertContains("control plane", detail.subtitle());
    assertContains("Control plane", row(detail.overview(), "Role"));
    assertContains(
        "scoped PAT", row(detail.quotaUsage(), "Source"));
    assertEquals("283 / 20,000", row(detail.quotaUsage(), "Requests"));
    assertEquals("15.77 MiB / 1 GiB", row(detail.quotaUsage(), "Bytes"));
    assertEquals("0 / 5,000", row(detail.quotaUsage(), "TCP"));
    assertEquals("within quota", row(detail.quotaUsage(), "Status"));
    assertEquals(41, detail.quotaPermille());
    assertEquals(true, detail.hasQuotaMeter());
    assertEquals(List.of(), detail.serving());
    assertEquals(List.of(), detail.configuredRoutes());
  }

  private static void replaceRefreshesListAndDetailLive() {
    TunnelCapabilities caps =
        capabilities(
            Optional.of(Duration.ofMinutes(60)),
            EnumSet.of(TunnelProtocol.HTTP),
            TunnelAuth.SSH_KEY,
            "60 min free, screening page");
    ProvidersViewModel viewModel = new ProvidersViewModel();
    viewModel.replace(
        snapshot(
            true,
            new ProviderQuotaSnapshot(
                List.of(new ProviderQuotaEntry("pinggy", 0, Optional.of(caps)))),
            ServiceListSnapshot.empty(),
            localMeter()),
        NOW);
    assertEquals(ProviderPoolState.STANDBY, tile(viewModel.list().tiles(), "pinggy").state());

    viewModel.replace(
        snapshot(
            true,
            new ProviderQuotaSnapshot(
                List.of(
                    new ProviderQuotaEntry(
                        "pinggy", 2, Optional.of(caps), EndpointHealth.UNHEALTHY))),
            ServiceListSnapshot.empty(),
            localMeter()),
        NOW + 1_000L);
    assertEquals(ProviderPoolState.DEGRADED, tile(viewModel.list().tiles(), "pinggy").state());
    assertEquals(ProviderPoolState.DEGRADED, viewModel.detail("pinggy").orElseThrow().state());

    viewModel.replace(
        snapshot(
            false,
            ProviderQuotaSnapshot.empty(),
            ServiceListSnapshot.empty(),
            localMeter()),
        NOW + 2_000L);
    assertEquals(ProviderPoolState.STANDBY, tile(viewModel.list().tiles(), "ngrok").state());
    assertEquals(Optional.empty(), viewModel.detail("pinggy"));
  }

  private static void rejectsInvalidInput() {
    ProvidersViewModel viewModel = new ProvidersViewModel();
    AppStateSnapshot valid =
        snapshot(true, ProviderQuotaSnapshot.empty(), ServiceListSnapshot.empty(), localMeter());
    assertThrows(NullPointerException.class, () -> viewModel.replace(null, NOW));
    assertThrows(IllegalArgumentException.class, () -> viewModel.replace(valid, -1L));
    assertThrows(NullPointerException.class, () -> viewModel.detail(null));
    assertThrows(IllegalArgumentException.class, () -> viewModel.detail(" "));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ProviderQuotaEntry("pinggy", -1, Optional.empty(), EndpointHealth.HEALTHY));
    assertThrows(
        NullPointerException.class,
        () -> new ProviderQuotaEntry("pinggy", 0, Optional.empty(), null));
  }

  private static AppStateSnapshot snapshot(
      boolean running,
      ProviderQuotaSnapshot quota,
      ServiceListSnapshot services,
      NgrokQuotaMeter meter) {
    return new AppStateSnapshot(
        running,
        false,
        true,
        services,
        quota,
        meter,
        new TokenManagementView("", Optional.empty(), Optional.empty()),
        List.of(),
        List.of(),
        List.of(),
        Map.of(),
        0);
  }

  private static NgrokQuotaMeter localMeter() {
    return NgrokQuotaMeter.local(
        new NgrokQuotaSnapshot(0L, 0L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
  }

  private static TunnelCapabilities capabilities(
      Optional<Duration> lifetime,
      java.util.Set<TunnelProtocol> protocols,
      TunnelAuth auth,
      String notes) {
    return new TunnelCapabilities(
        protocols,
        AddressShape.PUBLIC_URL,
        lifetime,
        lifetime.isPresent(),
        false,
        java.util.Set.of(auth),
        RunnerRequirement.ssh(),
        notes);
  }

  private static Endpoint endpoint(
      String service,
      TunnelProvider provider,
      String address,
      long generation,
      EndpointHealth health) {
    return new Endpoint(
        service,
        "phone-herdr",
        provider,
        TunnelOwner.SERVICE,
        address,
        generation,
        CREATED,
        FUTURE,
        health,
        ROTATE_AT,
        Optional.empty(),
        List.of());
  }

  private static Route route(String name, TunnelProvider provider, ShortcutMode shortcutMode) {
    return new Route(
        name,
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/" + name,
        "http://127.0.0.1:7684",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        provider,
        ResolutionMode.REDIRECT,
        TunnelOwner.SERVICE,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        shortcutMode,
        "ttyd");
  }

  private static ProviderListTile tile(List<ProviderListTile> tiles, String provider) {
    for (ProviderListTile tile : tiles) {
      if (tile.provider().equals(provider)) {
        return tile;
      }
    }
    throw new AssertionError("missing provider tile: " + provider);
  }

  private static ProviderRouteView routeView(List<ProviderRouteView> routes, String name) {
    for (ProviderRouteView route : routes) {
      if (route.name().equals(name)) {
        return route;
      }
    }
    throw new AssertionError("missing route view: " + name);
  }

  private static String row(List<ProviderInfoRow> rows, String label) {
    for (ProviderInfoRow row : rows) {
      if (row.label().equals(label)) {
        return row.value();
      }
    }
    throw new AssertionError("missing info row: " + label);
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
