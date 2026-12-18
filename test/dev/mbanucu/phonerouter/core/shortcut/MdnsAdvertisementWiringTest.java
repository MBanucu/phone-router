package dev.mbanucu.phonerouter.core.shortcut;

import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertEquals;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertThrows;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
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
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.TunnelHealthProbe;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** JVM wiring test: RouterHandler builds the tick-driven mDNS advertisement loop. */
public final class MdnsAdvertisementWiringTest {
  private static final long NOW = 4_000_000_000_000L;
  private static final long ENDPOINT_EXPIRES_AT = NOW + 3_600_000L;
  private static final String TOKEN = "mdns-wiring-token";
  private static final int DIRECTORY_PORT = 8787;
  private static final Candidate TUNNEL =
      new Candidate(CandidateKind.TUNNEL, "https://herdr.example", 3600, ENDPOINT_EXPIRES_AT);

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-mdns-wiring-test");
    try {
      advertisesDirectoryAndActiveLoopbackServicesOnly(directory.resolve("routes.db"));
      togglesHotspotOffAndOn(directory.resolve("toggle.db"));
      runtimeFlipSuppressesAndRestoresMdnsServiceAdvertisement(directory.resolve("mode-flip.db"));
      tracksManagedServiceLifecycle(directory.resolve("managed.db"));
      validatesWiringInputs(directory.resolve("validate.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS MdnsAdvertisementWiringTest");
  }

  private static void advertisesDirectoryAndActiveLoopbackServicesOnly(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
    routes.create(route("herdr", "http://127.0.0.1:7681", RouteStatus.ACTIVE, ShortcutMode.AUTO));
    routes.create(
        route("local", "http://127.0.0.1:7682", RouteStatus.ACTIVE, ShortcutMode.LOCAL_ONLY));
    routes.create(route("never", "http://127.0.0.1:7683", RouteStatus.ACTIVE, ShortcutMode.NEVER));
    routes.create(route("paused", "http://127.0.0.1:7684", RouteStatus.PAUSED, ShortcutMode.AUTO));
    routes.create(route("remote", "http://10.0.0.5:7685", RouteStatus.ACTIVE, ShortcutMode.AUTO));
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    for (String service : List.of("herdr", "local", "never", "paused", "remote")) {
      endpoints.flip(endpoint(service));
    }
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    MdnsAdvertisementLoop loop = fixture.loop();

    loop.tick();

    assertEquals(
        List.of("phone-router", "phone-router-herdr", "phone-router-local"),
        fixture.registrar.registeredInstances());
    ServiceAdvertisement directory = fixture.registrar.registers.get(0).advertisement;
    assertEquals(DIRECTORY_PORT, directory.port());
    assertEquals(Map.of("role", "directory"), directory.txt());
    assertEquals(7681, fixture.registrar.registers.get(1).advertisement.port());
    assertEquals(
        Map.of("role", "service", "service", "herdr"),
        fixture.registrar.registers.get(1).advertisement.txt());
    assertEquals(7682, fixture.registrar.registers.get(2).advertisement.port());
    assertEquals(
        List.of(),
        fixture.registrar.registeredInstances().stream()
            .filter(instance ->
                instance.contains("never")
                    || instance.contains("paused")
                    || instance.contains("remote"))
            .toList());
    loop.close();
  }

  private static void togglesHotspotOffAndOn(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    new SqliteRouteDao(fixture.database)
        .create(route("herdr", "http://127.0.0.1:7681", RouteStatus.ACTIVE, ShortcutMode.AUTO));
    endpoints.flip(endpoint("herdr"));
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    MdnsAdvertisementLoop loop = fixture.loop();

    loop.tick();
    assertEquals(2, fixture.registrar.registers.size());

    fixture.snapshots.clear();
    loop.tick();
    assertEquals(
        List.of("phone-router", "phone-router-herdr"), fixture.registrar.unregisteredInstances());
    assertEquals(2, fixture.registrar.registers.size());

    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    loop.tick();
    assertEquals(4, fixture.registrar.registers.size());
    loop.close();
    assertEquals(4, fixture.registrar.unregisters.size());
  }

  private static void runtimeFlipSuppressesAndRestoresMdnsServiceAdvertisement(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
    String upstream = "http://127.0.0.1:7681";
    routes.create(route("herdr", upstream, RouteStatus.ACTIVE, ShortcutMode.AUTO));
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    MdnsAdvertisementLoop loop = fixture.loop();

    loop.tick();
    assertEquals(
        List.of("phone-router", "phone-router-herdr"), fixture.registrar.registeredInstances());

    routes.update(route("herdr", upstream, RouteStatus.ACTIVE, ShortcutMode.NEVER));
    loop.tick();
    assertEquals(List.of("phone-router-herdr"), fixture.registrar.unregisteredInstances());
    assertEquals(2, fixture.registrar.registers.size());

    routes.update(route("herdr", upstream, RouteStatus.ACTIVE, ShortcutMode.LOCAL_ONLY));
    loop.tick();
    assertEquals(3, fixture.registrar.registers.size());
    assertEquals("phone-router-herdr", fixture.registrar.registers.get(2).advertisement.instance());
    loop.close();
  }

  private static void tracksManagedServiceLifecycle(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    MdnsAdvertisementLoop loop = fixture.loop();
    loop.tick();
    assertEquals(List.of("phone-router"), fixture.registrar.registeredInstances());

    assertEquals(
        201,
        send(fixture.handler, "POST", "/_admin/services", managed("live", 8080).toJson()).status());
    loop.tick();
    assertEquals(
        List.of("phone-router", "phone-router-live"), fixture.registrar.registeredInstances());
    assertEquals(
        8080, fixture.registrar.lastRegistration("phone-router-live").advertisement.port());

    assertEquals(204, send(fixture.handler, "DELETE", "/_admin/services/live", "").status());
    loop.tick();
    assertEquals(List.of("phone-router-live"), fixture.registrar.unregisteredInstances());
    assertEquals(2, fixture.registrar.registers.size());
    loop.close();
  }

  private static void validatesWiringInputs(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    MdnsAdvertisementTestSupport.FakeRegistrar registrar =
        new MdnsAdvertisementTestSupport.FakeRegistrar();
    MdnsAdvertisementTestSupport.RecordingLog log = new MdnsAdvertisementTestSupport.RecordingLog();
    assertThrows(
        IllegalArgumentException.class,
        () -> fixture.handler.mdnsAdvertisements(null, DIRECTORY_PORT, registrar, log));
    assertThrows(
        IllegalArgumentException.class,
        () -> fixture.handler.mdnsAdvertisements(fixture.enumerator, DIRECTORY_PORT, null, log));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            fixture.handler.mdnsAdvertisements(
                fixture.enumerator, DIRECTORY_PORT, registrar, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> fixture.handler.mdnsAdvertisements(fixture.enumerator, 0, registrar, log));
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final RouterHandler handler;
    final List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    final InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    final MdnsAdvertisementTestSupport.FakeRegistrar registrar =
        new MdnsAdvertisementTestSupport.FakeRegistrar();
    final MdnsAdvertisementTestSupport.RecordingLog log =
        new MdnsAdvertisementTestSupport.RecordingLog();

    Fixture(SqliteCliDatabase database, RouterHandler handler) {
      this.database = database;
      this.handler = handler;
    }

    MdnsAdvertisementLoop loop() {
      return handler.mdnsAdvertisements(enumerator, DIRECTORY_PORT, registrar, log);
    }
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    ForwarderTestSupport.applySchema(database);
    FakePlugin plugin = new FakePlugin();
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    registry.register(plugin);
    RouterHandler handler =
        new RouterHandler(database, TOKEN::equals, registry, (TunnelHealthProbe) address -> true);
    return new Fixture(database, handler);
  }

  private static Endpoint endpoint(String service) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        NOW,
        ENDPOINT_EXPIRES_AT,
        EndpointHealth.HEALTHY,
        ENDPOINT_EXPIRES_AT,
        Optional.empty(),
        List.of(TUNNEL));
  }

  private static Route route(
      String name, String upstream, RouteStatus status, ShortcutMode shortcutMode) {
    return new Route(
        name,
        Provider.TERMUX,
        Protocol.HTTP_API,
        "/" + name,
        upstream,
        AuthMode.PER_SERVICE_TOKEN,
        status,
        TunnelProvider.AUTO,
        ResolutionMode.DIRECTORY,
        TunnelOwner.SERVICE,
        UpdateMode.PULL_ONLY,
        HandoverMode.IMMEDIATE,
        shortcutMode,
        "");
  }

  private static ManagedService managed(String name, int port) {
    return new ManagedService(
        name,
        port,
        new ProviderStrategy(
            List.of(TunnelProvider.CLOUDFLARE_QUICK),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static Response send(RouterHandler handler, String method, String target, String body)
      throws Exception {
    Map<String, String> headers =
        body.isEmpty() ? Collections.emptyMap() : Map.of("Content-Type", "application/json");
    return handler.handle(
        new Request(method, target, headers, body.getBytes(StandardCharsets.UTF_8)));
  }

  private static InterfaceEnumerator.InterfaceSnapshot snapshot(
      String name, boolean up, String... addresses) throws IOException {
    List<java.net.InetAddress> parsed = new ArrayList<>();
    for (String address : addresses) {
      parsed.add(java.net.InetAddress.getByName(address));
    }
    return new InterfaceEnumerator.InterfaceSnapshot(name, up, parsed);
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static final class FakePlugin implements TunnelProviderPlugin {
    @Override
    public TunnelProvider id() {
      return TunnelProvider.CLOUDFLARE_QUICK;
    }

    @Override
    public TunnelCapabilities capabilities() {
      return new TunnelCapabilities(
          EnumSet.of(TunnelProtocol.HTTP),
          AddressShape.PUBLIC_URL,
          Optional.empty(),
          false,
          false,
          Set.of(TunnelAuth.NONE),
          RunnerRequirement.binary("cloudflared"),
          "no account");
    }

    @Override
    public TunnelEndpoint start(int localPort) {
      return new TunnelEndpoint(
          TunnelProvider.CLOUDFLARE_QUICK, "https://first.trycloudflare.com", Optional.empty());
    }

    @Override
    public EndpointHealth health() {
      return EndpointHealth.HEALTHY;
    }

    @Override
    public void stop() {}
  }
}
