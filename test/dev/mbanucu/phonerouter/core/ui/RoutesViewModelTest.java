package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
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
import java.util.List;
import java.util.Optional;

/** JVM tests for the Android-free Routes list, detail and resolve-preview view model. */
public final class RoutesViewModelTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long FUTURE = NOW + 41 * 60_000L;
  private static final long ROTATE_AT = NOW + 5 * 60_000L;
  private static final long PAST = NOW - 1_000L;

  public static void main(String[] args) {
    emptySnapshotShowsNoRoutes();
    listTilesShowHealthProviderGenerationAndEndpoint();
    localOnlyTileHidesPublicEndpointAndTunnelCandidate();
    missingExpiredUnhealthyAndUnknownEndpointsAreLabelled();
    detailRanksCandidatesAndShowsHealthExpiryAndProvider();
    neverShortcutModeHidesLocalCandidates();
    replaceMergesOfflineRoutesAndLiveEndpointUpdates();
    resolvePreviewReportsNotFoundExpiredLocalOnlyAndResolved();
    rejectsInvalidInput();
    System.out.println("PASS RoutesViewModelTest");
  }

  private static void emptySnapshotShowsNoRoutes() {
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(ServiceListSnapshot.empty(), List.of());

    RouteListView view = viewModel.list(NOW);

    assertEquals(true, view.empty());
    assertEquals("0 routes", view.countLabel());
    assertEquals("No routes yet", view.emptyText());
    assertEquals(List.of(), view.tiles());

    viewModel.replace(ServiceListSnapshot.empty(), List.of(route("herdr", ShortcutMode.AUTO)));
    assertEquals("1 route", viewModel.list(NOW).countLabel());
  }

  private static void listTilesShowHealthProviderGenerationAndEndpoint() {
    Route route = route("herdr", ShortcutMode.AUTO);
    Endpoint endpoint =
        endpoint(
            "herdr",
            "pinggy",
            TunnelOwner.SERVICE,
            "https://a1b2-pinggy.link",
            3,
            FUTURE,
            EndpointHealth.HEALTHY,
            List.of());
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("herdr", Optional.of(endpoint), ShortcutMode.AUTO))),
        List.of(route));

    RouteListView view = viewModel.list(NOW);

    assertEquals(false, view.empty());
    assertEquals("1 route", view.countLabel());
    assertEquals(1, view.tiles().size());
    RouteListTile tile = view.tiles().get(0);
    assertEquals("herdr", tile.name());
    assertEquals(RouteHealthState.HEALTHY, tile.health());
    assertEquals("healthy", tile.health().label());
    assertContains("/herdr", tile.summary());
    assertContains("pinggy", tile.summary());
    assertContains("gen 3", tile.summary());
    assertContains("https://a1b2-pinggy.link", tile.summary());
  }

  private static void localOnlyTileHidesPublicEndpointAndTunnelCandidate() {
    Route localOnly = route("files", ShortcutMode.LOCAL_ONLY);
    Endpoint endpoint =
        endpoint(
            "files",
            "pinggy",
            TunnelOwner.SERVICE,
            "https://secret.trycloudflare.com",
            2,
            FUTURE,
            EndpointHealth.HEALTHY,
            List.of(
                candidate(CandidateKind.LOOPBACK, "127.0.0.1:7684", FUTURE),
                candidate(CandidateKind.LAN, "192.168.1.20:7684", FUTURE),
                candidate(CandidateKind.TUNNEL, "https://secret.trycloudflare.com", FUTURE)));
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("files", Optional.of(endpoint), ShortcutMode.LOCAL_ONLY))),
        List.of(localOnly));

    RouteListTile tile = viewModel.list(NOW).tiles().get(0);

    assertEquals(RouteHealthState.LOCAL_ONLY, tile.health());
    assertEquals("local-only", tile.health().label());
    assertContains("/files", tile.summary());
    assertContains("LAN shortcut", tile.summary());
    assertContains("no public endpoint", tile.summary());
    assertNotContains(tile.summary(), "secret.trycloudflare.com");

    RouteDetailView detail = viewModel.detail("files", NOW).orElseThrow();
    assertContains("no public endpoint", detail.endpoint());
    assertNotContains(detail.endpoint(), "secret.trycloudflare.com");
    assertEquals(2, detail.candidates().size());
    for (RouteCandidateView candidate : detail.candidates()) {
      assertNotContains(candidate.address(), "secret.trycloudflare.com");
      assertNotContains(candidate.kindLabel(), "tunnel");
    }
  }

  private static void missingExpiredUnhealthyAndUnknownEndpointsAreLabelled() {
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(
                new ServiceListEntry("missing", Optional.empty(), ShortcutMode.AUTO),
                new ServiceListEntry(
                    "stale",
                    Optional.of(
                        endpoint(
                            "stale",
                            "pinggy",
                            TunnelOwner.SERVICE,
                            "https://stale.link",
                            1,
                            PAST,
                            EndpointHealth.HEALTHY,
                            List.of())),
                    ShortcutMode.AUTO),
                new ServiceListEntry(
                    "sick",
                    Optional.of(
                        endpoint(
                            "sick",
                            "pinggy",
                            TunnelOwner.SERVICE,
                            "https://sick.link",
                            1,
                            FUTURE,
                            EndpointHealth.UNHEALTHY,
                            List.of())),
                    ShortcutMode.AUTO),
                new ServiceListEntry(
                    "mystery",
                    Optional.of(
                        endpoint(
                            "mystery",
                            "pinggy",
                            TunnelOwner.SERVICE,
                            "https://mystery.link",
                            1,
                            FUTURE,
                            EndpointHealth.UNKNOWN,
                            List.of())),
                    ShortcutMode.AUTO))),
        List.of(
            route("missing", ShortcutMode.AUTO),
            route("stale", ShortcutMode.AUTO),
            route("sick", ShortcutMode.AUTO),
            route("mystery", ShortcutMode.AUTO)));

    List<RouteListTile> tiles = viewModel.list(NOW).tiles();

    assertEquals(RouteHealthState.NO_ENDPOINT, tile(tiles, "missing").health());
    assertContains("no endpoint", tile(tiles, "missing").summary());
    assertEquals(RouteHealthState.EXPIRED, tile(tiles, "stale").health());
    assertEquals(RouteHealthState.UNHEALTHY, tile(tiles, "sick").health());
    assertEquals(RouteHealthState.UNKNOWN, tile(tiles, "mystery").health());
  }

  private static void detailRanksCandidatesAndShowsHealthExpiryAndProvider() {
    Route route = route("herdr", ShortcutMode.AUTO);
    Endpoint endpoint =
        endpoint(
            "herdr",
            "pinggy",
            TunnelOwner.SERVICE,
            "https://a1b2-pinggy.link",
            3,
            FUTURE,
            EndpointHealth.HEALTHY,
            List.of(
                candidate(CandidateKind.HOTSPOT, "192.168.43.1:7684", FUTURE),
                candidate(CandidateKind.LOOPBACK, "127.0.0.1:7684", FUTURE),
                candidate(CandidateKind.LAN, "192.168.99.9:7684", PAST)));
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("herdr", Optional.of(endpoint), ShortcutMode.AUTO))),
        List.of(route));

    RouteDetailView detail = viewModel.detail("herdr", NOW).orElseThrow();

    assertEquals("herdr", detail.name());
    assertEquals(true, detail.configured());
    assertContains("/herdr", detail.subtitle());
    assertContains("website", detail.subtitle());
    assertContains("auth required", detail.subtitle());
    assertEquals(RouteHealthState.HEALTHY, detail.health());
    assertEquals("healthy", detail.health().label());
    assertEquals("https://a1b2-pinggy.link", detail.endpoint());
    assertEquals("3", detail.generation());
    assertEquals("pinggy (gadget-managed)", detail.provider());
    assertEquals("http://127.0.0.1:7681", detail.upstream());
    assertContains("in 41m 0s", detail.expiry());
    assertContains("rotate in 5m 0s", detail.expiry());
    assertEquals(3, detail.candidates().size());
    assertEquals(1, detail.candidates().get(0).rank());
    assertEquals("loopback", detail.candidates().get(0).kindLabel());
    assertEquals("127.0.0.1:7684", detail.candidates().get(0).address());
    assertEquals(2, detail.candidates().get(1).rank());
    assertEquals("hotspot LAN", detail.candidates().get(1).kindLabel());
    assertEquals("192.168.43.1:7684", detail.candidates().get(1).address());
    assertEquals(3, detail.candidates().get(2).rank());
    assertEquals("tunnel", detail.candidates().get(2).kindLabel());
    assertEquals("https://a1b2-pinggy.link", detail.candidates().get(2).address());
  }

  private static void neverShortcutModeHidesLocalCandidates() {
    Route route = route("herdr", ShortcutMode.NEVER);
    Endpoint endpoint =
        endpoint(
            "herdr",
            "pinggy",
            TunnelOwner.SERVICE,
            "https://a1b2-pinggy.link",
            1,
            FUTURE,
            EndpointHealth.HEALTHY,
            List.of(
                candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", FUTURE),
                candidate(CandidateKind.LAN, "192.168.1.20:7681", FUTURE)));
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("herdr", Optional.of(endpoint), ShortcutMode.NEVER))),
        List.of(route));

    List<RouteCandidateView> candidates = viewModel.detail("herdr", NOW).orElseThrow().candidates();

    assertEquals(1, candidates.size());
    assertEquals("tunnel", candidates.get(0).kindLabel());
    assertEquals("https://a1b2-pinggy.link", candidates.get(0).address());
  }

  private static void replaceMergesOfflineRoutesAndLiveEndpointUpdates() {
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(ServiceListSnapshot.empty(), List.of(route("offline", ShortcutMode.AUTO)));

    RouteListTile offline = viewModel.list(NOW).tiles().get(0);
    assertEquals(RouteHealthState.NO_ENDPOINT, offline.health());
    assertEquals("1 route", viewModel.list(NOW).countLabel());

    Endpoint first =
        endpoint(
            "offline",
            "pinggy",
            TunnelOwner.SERVICE,
            "https://one.link",
            1,
            FUTURE,
            EndpointHealth.HEALTHY,
            List.of());
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("offline", Optional.of(first), ShortcutMode.AUTO))),
        List.of(route("offline", ShortcutMode.AUTO)));
    assertContains("gen 1", viewModel.list(NOW).tiles().get(0).summary());
    assertContains("https://one.link", viewModel.list(NOW).tiles().get(0).summary());

    Endpoint second =
        endpoint(
            "offline",
            "pinggy",
            TunnelOwner.SERVICE,
            "https://two.link",
            2,
            FUTURE,
            EndpointHealth.HEALTHY,
            List.of());
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("offline", Optional.of(second), ShortcutMode.AUTO))),
        List.of(route("offline", ShortcutMode.AUTO)));
    RouteListTile live = viewModel.list(NOW).tiles().get(0);
    assertContains("gen 2", live.summary());
    assertContains("https://two.link", live.summary());
    assertEquals("2", viewModel.detail("offline", NOW).orElseThrow().generation());
  }

  private static void resolvePreviewReportsNotFoundExpiredLocalOnlyAndResolved() {
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(ServiceListSnapshot.empty(), List.of(route("missing", ShortcutMode.AUTO)));

    assertEquals("Resolve: route not found", viewModel.resolvePreview("other", NOW));
    assertEquals("Resolve: 404 (no endpoint)", viewModel.resolvePreview("missing", NOW));

    Endpoint expired =
        endpoint(
            "missing",
            "pinggy",
            TunnelOwner.SERVICE,
            "https://old.link",
            1,
            PAST,
            EndpointHealth.HEALTHY,
            List.of());
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("missing", Optional.of(expired), ShortcutMode.AUTO))),
        List.of(route("missing", ShortcutMode.AUTO)));
    assertEquals("Resolve: 404 (expired)", viewModel.resolvePreview("missing", NOW));

    Route localOnly = route("files", ShortcutMode.LOCAL_ONLY);
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("files", Optional.empty(), ShortcutMode.LOCAL_ONLY))),
        List.of(localOnly));
    assertEquals(
        "Resolve: local-only (no public endpoint)", viewModel.resolvePreview("files", NOW));

    Endpoint healthy =
        endpoint(
            "herdr",
            "pinggy",
            TunnelOwner.SERVICE,
            "https://live.link",
            4,
            FUTURE,
            EndpointHealth.HEALTHY,
            List.of(candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", FUTURE)));
    viewModel.replace(
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("herdr", Optional.of(healthy), ShortcutMode.AUTO))),
        List.of(route("herdr", ShortcutMode.AUTO)));
    assertEquals(
        "Resolve: https://live.link (generation 4, 2 candidates)",
        viewModel.resolvePreview("herdr", NOW));
  }

  private static void rejectsInvalidInput() {
    RoutesViewModel viewModel = new RoutesViewModel();
    assertThrows(IllegalArgumentException.class, () -> viewModel.list(-1L));
    assertThrows(IllegalArgumentException.class, () -> viewModel.detail(" ", NOW));
    assertThrows(NullPointerException.class, () -> viewModel.detail(null, NOW));
    assertThrows(NullPointerException.class, () -> viewModel.replace(null, List.of()));
    assertThrows(
        NullPointerException.class, () -> viewModel.replace(ServiceListSnapshot.empty(), null));
    assertEquals(Optional.empty(), viewModel.detail("absent", NOW));
    assertThrows(IllegalArgumentException.class, () -> viewModel.resolvePreview(" ", NOW));
  }

  private static RouteListTile tile(List<RouteListTile> tiles, String name) {
    for (RouteListTile tile : tiles) {
      if (tile.name().equals(name)) {
        return tile;
      }
    }
    throw new AssertionError("missing tile: " + name);
  }

  private static Route route(String name, ShortcutMode shortcutMode) {
    return new Route(
        name,
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/" + name,
        "http://127.0.0.1:7681",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.PINGGY,
        ResolutionMode.REDIRECT,
        TunnelOwner.SERVICE,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        shortcutMode,
        "ttyd");
  }

  private static Endpoint endpoint(
      String service,
      String provider,
      TunnelOwner owner,
      String address,
      long generation,
      long expiresAt,
      EndpointHealth health,
      List<Candidate> candidates) {
    long issuedAt = expiresAt > NOW ? NOW : expiresAt - 1_000L;
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.fromWire(provider),
        owner,
        address,
        generation,
        issuedAt,
        expiresAt,
        health,
        ROTATE_AT,
        Optional.empty(),
        candidates);
  }

  private static Candidate candidate(CandidateKind kind, String address, long expiresAt) {
    return new Candidate(kind, address, 30L, expiresAt);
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
