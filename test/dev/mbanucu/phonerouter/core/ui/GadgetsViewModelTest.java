package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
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
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** JVM tests for the Android-free Gadgets list/detail view model. */
public final class GadgetsViewModelTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long CREATED = NOW - 60_000L;
  private static final long FUTURE = NOW + 41 * 60_000L;
  private static final long ROTATE_AT = NOW + 5 * 60_000L;
  private static final long PAST = NOW - 1_000L;

  public static void main(String[] args) {
    emptyListShowsNoGadgets();
    listTilesShowConnectionStatusTokenIdAndLastSeen();
    detailShowsConnectionTokenRoutesEndpointAndCreation();
    offlineAndRevokedDetailsFailClosed();
    localOnlyRouteHidesPublicEndpointInDetail();
    replaceRefreshesLiveFromSharedSnapshot();
    rejectsInvalidInput();
    System.out.println("PASS GadgetsViewModelTest");
  }

  private static void emptyListShowsNoGadgets() {
    GadgetsViewModel viewModel = new GadgetsViewModel();
    viewModel.replace(List.of(), ServiceListSnapshot.empty(), List.of());

    GadgetListView empty = viewModel.list(NOW);

    assertEquals(true, empty.empty());
    assertEquals("0 gadgets", empty.countLabel());
    assertEquals("No gadgets yet", empty.emptyText());
    assertEquals(List.of(), empty.tiles());

    viewModel.replace(
        List.of(gadget("phone-herdr", Provider.TERMUX, true)),
        ServiceListSnapshot.empty(),
        List.of());
    assertEquals("1 gadget", viewModel.list(NOW).countLabel());
  }

  private static void listTilesShowConnectionStatusTokenIdAndLastSeen() {
    GadgetSummary connected = gadget("phone-herdr", Provider.TERMUX, true);
    GadgetSummary offline =
        new GadgetSummary(
            "nixos-laptop",
            Provider.NIXOS,
            true,
            Optional.of("pr_gad_...c21d"),
            Optional.of(CREATED),
            "adb");
    GadgetSummary revoked = gadget("old-tablet", Provider.PHONE_APPS, false);
    GadgetsViewModel viewModel = new GadgetsViewModel();
    viewModel.replace(
        List.of(connected, offline, revoked),
        ServiceListSnapshot.empty(),
        List.of(
            new GadgetPresence("phone-herdr", true, OptionalLong.of(NOW - 1_000L)),
            new GadgetPresence("nixos-laptop", false, OptionalLong.of(NOW - 3 * 3_600_000L)),
            new GadgetPresence("old-tablet", true, OptionalLong.of(NOW))));

    GadgetListView view = viewModel.list(NOW);

    assertEquals(false, view.empty());
    assertEquals("3 gadgets", view.countLabel());
    GadgetListTile herdr = tile(view.tiles(), "phone-herdr");
    assertEquals(GadgetConnectionState.CONNECTED, herdr.state());
    assertEquals("connected", herdr.state().label());
    assertContains("termux", herdr.summary());
    assertContains("token pr_gad_...8f3a", herdr.summary());
    assertContains("last seen now", herdr.summary());

    GadgetListTile laptop = tile(view.tiles(), "nixos-laptop");
    assertEquals(GadgetConnectionState.OFFLINE, laptop.state());
    assertEquals("offline", laptop.state().label());
    assertContains("last seen 3 h ago", laptop.summary());

    GadgetListTile tablet = tile(view.tiles(), "old-tablet");
    assertEquals(GadgetConnectionState.REVOKED, tablet.state());
    assertEquals("revoked", tablet.state().label());
    assertContains("token revoked", tablet.summary());
  }

  private static void detailShowsConnectionTokenRoutesEndpointAndCreation() {
    Endpoint endpoint =
        endpoint(
            "herdr",
            "phone-herdr",
            "https://a1b2-pinggy.link",
            3,
            FUTURE,
            ROTATE_AT,
            EndpointHealth.HEALTHY);
    ServiceListSnapshot services =
        new ServiceListSnapshot(
            List.of(
                new ServiceListEntry(
                    "herdr",
                    Optional.of(endpoint),
                    ShortcutMode.AUTO,
                    Optional.of(route("herdr", ShortcutMode.AUTO)))));
    GadgetsViewModel viewModel = new GadgetsViewModel();
    viewModel.replace(
        List.of(gadget("phone-herdr", Provider.TERMUX, true)),
        services,
        List.of(new GadgetPresence("phone-herdr", true, OptionalLong.of(NOW - 8_000L))));

    GadgetDetailView detail = viewModel.detail("phone-herdr", NOW, ZoneOffset.UTC).orElseThrow();

    assertEquals("phone-herdr", detail.name());
    assertEquals(GadgetConnectionState.CONNECTED, detail.state());
    assertContains("termux", detail.subtitle());
    assertContains("last seen now", detail.subtitle());
    assertContains("WSS connected", detail.session());
    assertContains("heartbeat 8 s ago", detail.session());
    assertContains("gen 3", detail.snapshot());
    assertContains("in sync", detail.snapshot());
    assertEquals("pr_gad_...8f3a", detail.tokenId());
    assertContains("today 22:12", detail.tokenCreated());
    assertContains("via ui", detail.tokenCreated());
    assertEquals("termux", detail.defaultProvider());
    assertEquals(1, detail.routes().size());
    GadgetRouteView route = detail.routes().get(0);
    assertEquals("herdr", route.name());
    assertEquals("/herdr \u2192 http://127.0.0.1:7684", route.target());
    assertContains("https://a1b2-pinggy.link", route.summary());
    assertContains("gen 3", route.summary());
    assertContains("healthy", route.summary());
    assertEquals("https://a1b2-pinggy.link", detail.currentEndpoint());
    assertEquals("3", detail.generation());
    assertContains("in 41m 0s", detail.expiry());
    assertContains("rotate in 5m 0s", detail.expiry());
    assertEquals("healthy", detail.health());
    assertEquals(List.of("herdr"), viewModel.ownedServices("phone-herdr"));
  }

  private static void offlineAndRevokedDetailsFailClosed() {
    GadgetsViewModel viewModel = new GadgetsViewModel();
    viewModel.replace(
        List.of(
            new GadgetSummary(
                "offline-agent",
                Provider.NIXOS,
                true,
                Optional.of("pr_gad_...8f3a"),
                Optional.empty(),
                ""),
            gadget("old-agent", Provider.TERMUX, false)),
        ServiceListSnapshot.empty(),
        List.of(
            new GadgetPresence("offline-agent", false, OptionalLong.of(NOW - 3 * 3_600_000L)),
            new GadgetPresence("old-agent", true, OptionalLong.of(NOW))));

    GadgetDetailView offline = viewModel.detail("offline-agent", NOW, ZoneOffset.UTC).orElseThrow();
    assertEquals(GadgetConnectionState.OFFLINE, offline.state());
    assertContains("WSS offline", offline.session());
    assertContains("last seen 3 h ago", offline.session());
    assertEquals("no registered routes", offline.snapshot());
    assertEquals("none", offline.currentEndpoint());
    assertEquals("none", offline.generation());
    assertEquals("none", offline.expiry());
    assertEquals("no endpoint", offline.health());
    assertEquals("not recorded", offline.tokenCreated());
    assertEquals(List.of(), offline.routes());

    GadgetDetailView revoked = viewModel.detail("old-agent", NOW, ZoneOffset.UTC).orElseThrow();
    assertEquals(GadgetConnectionState.REVOKED, revoked.state());
    assertContains("token revoked", revoked.session());
    assertEquals("none", revoked.tokenId());
    assertEquals(Optional.empty(), viewModel.detail("missing", NOW, ZoneOffset.UTC));

    GadgetsViewModel missingPresence = new GadgetsViewModel();
    missingPresence.replace(
        List.of(
            new GadgetSummary(
                "fresh-agent",
                Provider.TERMUX,
                true,
                Optional.of("pr_gad_...8f3a"),
                Optional.empty(),
                "")),
        ServiceListSnapshot.empty(),
        List.of());
    GadgetDetailView fresh =
        missingPresence.detail("fresh-agent", NOW, ZoneOffset.UTC).orElseThrow();
    assertContains("no session recorded", fresh.session());
    assertEquals("offline", fresh.state().label());
  }

  private static void localOnlyRouteHidesPublicEndpointInDetail() {
    Endpoint endpoint =
        endpoint(
            "files",
            "phone-herdr",
            "https://secret.trycloudflare.com",
            1,
            FUTURE,
            ROTATE_AT,
            EndpointHealth.HEALTHY);
    ServiceListSnapshot services =
        new ServiceListSnapshot(
            List.of(
                new ServiceListEntry(
                    "files",
                    Optional.of(endpoint),
                    ShortcutMode.LOCAL_ONLY,
                    Optional.of(route("files", ShortcutMode.LOCAL_ONLY)))));
    GadgetsViewModel viewModel = new GadgetsViewModel();
    viewModel.replace(
        List.of(gadget("phone-herdr", Provider.TERMUX, true)),
        services,
        List.of(new GadgetPresence("phone-herdr", true, OptionalLong.of(NOW))));

    GadgetDetailView detail = viewModel.detail("phone-herdr", NOW, ZoneOffset.UTC).orElseThrow();

    assertContains("no public endpoint", detail.currentEndpoint());
    assertNotContains(detail.currentEndpoint(), "secret.trycloudflare.com");
    assertContains("no public endpoint", detail.routes().get(0).summary());
    assertNotContains(detail.routes().get(0).summary(), "secret.trycloudflare.com");
  }

  private static void replaceRefreshesLiveFromSharedSnapshot() {
    GadgetsViewModel viewModel = new GadgetsViewModel();
    viewModel.replace(
        List.of(gadget("phone-herdr", Provider.TERMUX, true)),
        ServiceListSnapshot.empty(),
        List.of(new GadgetPresence("phone-herdr", true, OptionalLong.of(NOW))));
    assertEquals(GadgetConnectionState.CONNECTED, viewModel.list(NOW).tiles().get(0).state());

    viewModel.replace(
        List.of(gadget("phone-herdr", Provider.TERMUX, true)),
        ServiceListSnapshot.empty(),
        List.of(new GadgetPresence("phone-herdr", false, OptionalLong.empty())));
    assertEquals(GadgetConnectionState.OFFLINE, viewModel.list(NOW).tiles().get(0).state());

    viewModel.replace(
        List.of(gadget("phone-herdr", Provider.TERMUX, false)),
        ServiceListSnapshot.empty(),
        List.of());
    assertEquals(GadgetConnectionState.REVOKED, viewModel.list(NOW).tiles().get(0).state());
  }

  private static void rejectsInvalidInput() {
    GadgetsViewModel viewModel = new GadgetsViewModel();
    viewModel.replace(
        List.of(gadget("g", Provider.TERMUX, true)), ServiceListSnapshot.empty(), List.of());
    assertThrows(IllegalArgumentException.class, () -> viewModel.list(-1L));
    assertThrows(IllegalArgumentException.class, () -> viewModel.detail(" ", NOW));
    assertThrows(IllegalArgumentException.class, () -> viewModel.detail("g", -1L));
    assertThrows(
        NullPointerException.class,
        () -> viewModel.replace(null, ServiceListSnapshot.empty(), List.of()));
    assertThrows(NullPointerException.class, () -> viewModel.replace(List.of(), null, List.of()));
    assertThrows(
        NullPointerException.class,
        () -> viewModel.replace(List.of(), ServiceListSnapshot.empty(), null));
    assertThrows(
        IllegalArgumentException.class, () -> new GadgetSummary(" ", Provider.TERMUX, true));
    assertThrows(
        IllegalArgumentException.class, () -> new GadgetPresence("g", false, OptionalLong.of(-1L)));
  }

  private static GadgetSummary gadget(String name, Provider provider, boolean active) {
    return new GadgetSummary(
        name,
        provider,
        active,
        active ? Optional.of("pr_gad_...8f3a") : Optional.empty(),
        Optional.of(CREATED),
        "ui");
  }

  private static GadgetListTile tile(List<GadgetListTile> tiles, String name) {
    for (GadgetListTile tile : tiles) {
      if (tile.name().equals(name)) {
        return tile;
      }
    }
    throw new AssertionError("missing tile: " + name);
  }

  private static Endpoint endpoint(
      String service,
      String gadget,
      String address,
      long generation,
      long expiresAt,
      long leaseExpiresAt,
      EndpointHealth health) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.PINGGY,
        TunnelOwner.SERVICE,
        address,
        generation,
        NOW - 60_000L,
        expiresAt,
        health,
        leaseExpiresAt,
        Optional.empty(),
        List.of());
  }

  private static Route route(String name, ShortcutMode shortcutMode) {
    return new Route(
        name,
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/" + name,
        "http://127.0.0.1:7684",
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
