package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for cataloguing route and endpoint DAOs into the service list snapshot. */
public final class ServiceCatalogTest {
  private static final long ISSUED_AT = 1_700_000_000_000L;
  private static final long EXPIRES_AT = ISSUED_AT + 300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-service-catalog-test");
    try {
      emptyDatabaseProducesEmptySnapshot(directory.resolve("empty.db"));
      collectsRoutesAndEndpointsSortedWithDefaults(directory.resolve("combined.db"));
      refreshesLiveRegistrationsAndGenerations(directory.resolve("live.db"));
      catalogCarriesRouteDetailsForRoutesViewModel(directory.resolve("view-model.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS ServiceCatalogTest");
  }

  private static void emptyDatabaseProducesEmptySnapshot(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);

    ServiceListSnapshot snapshot = fixture.catalog.snapshot();

    assertEquals(List.of(), snapshot.entries());
  }

  private static void collectsRoutesAndEndpointsSortedWithDefaults(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    fixture.routes.create(route("zeta", ShortcutMode.LOCAL_ONLY));
    fixture.routes.create(route("alpha", ShortcutMode.NEVER));
    fixture.endpoints.flip(endpoint("middle", "gadget-middle", 1));
    fixture.endpoints.flip(
        new Endpoint(
            "alpha",
            "gadget-alpha",
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelOwner.SUPERVISED,
            "https://alpha.trycloudflare.com",
            1,
            ISSUED_AT,
            EXPIRES_AT,
            EndpointHealth.UNHEALTHY,
            EXPIRES_AT,
            Optional.empty(),
            List.of()));

    ServiceListSnapshot snapshot = fixture.catalog.snapshot();

    assertEquals(
        List.of("alpha", "middle", "zeta"),
        snapshot.entries().stream().map(ServiceListEntry::name).toList());
    ServiceListEntry alpha = snapshot.entries().get(0);
    assertEquals(true, alpha.endpoint().isPresent());
    assertEquals(1L, alpha.endpoint().get().generation());
    assertEquals(EndpointHealth.UNHEALTHY, alpha.endpoint().get().health());
    assertEquals(EXPIRES_AT, alpha.endpoint().get().expiresAt());
    assertEquals(ShortcutMode.NEVER, alpha.shortcutMode());
    ServiceListEntry middle = snapshot.entries().get(1);
    assertEquals("https://middle.trycloudflare.com", middle.endpoint().get().endpoint());
    assertEquals(ShortcutMode.AUTO, middle.shortcutMode());
    ServiceListEntry zeta = snapshot.entries().get(2);
    assertEquals(Optional.empty(), zeta.endpoint());
    assertEquals(ShortcutMode.LOCAL_ONLY, zeta.shortcutMode());
  }

  private static void refreshesLiveRegistrationsAndGenerations(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    assertEquals(0, fixture.catalog.snapshot().entries().size());

    fixture.routes.create(route("herdr", ShortcutMode.AUTO));
    assertEquals(1, fixture.catalog.snapshot().entries().size());
    assertEquals(Optional.empty(), fixture.catalog.snapshot().entries().get(0).endpoint());

    fixture.endpoints.flip(endpoint("herdr", "gadget-one", 1));
    ServiceListEntry first = fixture.catalog.snapshot().entries().get(0);
    assertEquals(1L, first.endpoint().orElseThrow().generation());

    fixture.endpoints.flip(
        new Endpoint(
            "herdr",
            "gadget-one",
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelOwner.SUPERVISED,
            "https://rotated.trycloudflare.com",
            1,
            ISSUED_AT,
            EXPIRES_AT + 10_000L,
            EndpointHealth.HEALTHY,
            EXPIRES_AT + 10_000L,
            Optional.empty(),
            List.of()));
    ServiceListEntry rotated = fixture.catalog.snapshot().entries().get(0);
    assertEquals(2L, rotated.endpoint().orElseThrow().generation());
    assertEquals("https://rotated.trycloudflare.com", rotated.endpoint().orElseThrow().endpoint());
  }

  private static void catalogCarriesRouteDetailsForRoutesViewModel(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    fixture.routes.create(route("herdr", ShortcutMode.AUTO));
    fixture.endpoints.flip(endpoint("herdr", "gadget-one", 1));
    ServiceListEntry entry = fixture.catalog.snapshot().entries().get(0);

    assertEquals(true, entry.route().isPresent());
    assertEquals("/herdr", entry.route().orElseThrow().publicPath());
    RoutesViewModel viewModel = new RoutesViewModel();
    viewModel.replace(fixture.catalog.snapshot(), fixture.routes.findAll());
    RouteListTile tile = viewModel.list(ISSUED_AT).tiles().get(0);
    assertContains("herdr", tile.summary());
    assertContains("https://herdr.trycloudflare.com", tile.summary());
    assertContains("gen 1", tile.summary());
    assertEquals(RouteHealthState.HEALTHY, tile.health());
    RouteDetailView detail = viewModel.detail("herdr", ISSUED_AT).orElseThrow();
    assertContains("in 5m 0s", detail.expiry());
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
        TunnelProvider.CLOUDFLARE_QUICK,
        ResolutionMode.REDIRECT,
        TunnelOwner.SUPERVISED,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        shortcutMode,
        "");
  }

  private static Endpoint endpoint(String service, String gadget, long generation) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://" + service + ".trycloudflare.com",
        generation,
        ISSUED_AT,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        EXPIRES_AT,
        Optional.empty(),
        List.of());
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static final class Fixture {
    private final SqliteRouteDao routes;
    private final SqliteEndpointDao endpoints;
    private final ServiceCatalog catalog;

    private Fixture(SqliteRouteDao routes, SqliteEndpointDao endpoints) {
      this.routes = routes;
      this.endpoints = endpoints;
      this.catalog = new ServiceCatalog(routes, endpoints);
    }

    private static Fixture open(Path databaseFile) {
      SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      return new Fixture(new SqliteRouteDao(database), new SqliteEndpointDao(database));
    }
  }
}
