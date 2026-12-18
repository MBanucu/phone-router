package dev.mbanucu.phonerouter.core.shortcut;

import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.EchoServer;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.RecordingLog;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.applySchema;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertConnectRefused;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertEcho;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertEquals;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertThrows;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertTrue;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.privateBindableAddress;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.snapshot;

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

/**
 * JVM wiring test: RouterService tick drives LAN forwarding for managed and registered services.
 */
public final class LanForwarderWiringTest {
  private static final long NOW = 4_000_000_000_000L;
  private static final long ENDPOINT_EXPIRES_AT = NOW + 3_600_000L;
  private static final String TOKEN = "lan-forwarder-wiring-token";
  private static final Candidate TUNNEL =
      new Candidate(CandidateKind.TUNNEL, "https://herdr.example", 3600, ENDPOINT_EXPIRES_AT);

  public static void main(String[] args) throws Exception {
    String host = privateBindableAddress();
    Path directory = Files.createTempDirectory("phone-router-lan-forwarder-wiring-test");
    try {
      tickForwardsRegisteredLoopbackRouteAndStopsWhenHotspotTurnsOff(
          host, directory.resolve("route.db"));
      managedServiceStartsForwardingAndStopsAfterDelete(host, directory.resolve("managed.db"));
      skipsNeverShortcutModePausedRoutesAndNonLoopbackUpstreams(
          host, directory.resolve("policy.db"));
      validatesWiringInputs(host, directory.resolve("validate.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS LanForwarderWiringTest");
  }

  private static void tickForwardsRegisteredLoopbackRouteAndStopsWhenHotspotTurnsOff(
      String host, Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    try (EchoServer echo = new EchoServer()) {
      SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
      routes.create(
          route("herdr", "http://127.0.0.1:" + echo.port(), RouteStatus.ACTIVE, ShortcutMode.AUTO));
      new SqliteEndpointDao(fixture.database).flip(endpoint("herdr"));
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      RecordingLog log = new RecordingLog();
      InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
      try (LanForwarder forwarder = fixture.handler.localForwarder(enumerator, log)) {
        forwarder.tick();

        assertEcho(host, echo.port(), "ping");
        assertEquals(1, forwarder.bindingCount());
        assertTrue(
            log.infoContains("lan forwarder started herdr " + host + ":" + echo.port()),
            "expected started transition log");

        snapshots.clear();
        forwarder.tick();

        assertEquals(0, forwarder.bindingCount());
        assertConnectRefused(host, echo.port());
        assertTrue(
            log.infoContains("lan forwarder stopped herdr " + host + ":" + echo.port()),
            "expected stopped transition log");
      }
    }
  }

  private static void managedServiceStartsForwardingAndStopsAfterDelete(
      String host, Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    try (EchoServer echo = new EchoServer()) {
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("rndis0", true, host));
      RecordingLog log = new RecordingLog();
      InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
      try (LanForwarder forwarder = fixture.handler.localForwarder(enumerator, log)) {
        assertEquals(
            201,
            send(fixture.handler, "POST", "/_admin/services", managed("live", echo.port()).toJson())
                .status());
        forwarder.tick();

        assertEcho(host, echo.port(), "managed");
        assertEquals(1, forwarder.bindingCount());

        assertEquals(204, send(fixture.handler, "DELETE", "/_admin/services/live", "").status());
        forwarder.tick();

        assertEquals(0, forwarder.bindingCount());
        assertConnectRefused(host, echo.port());
        assertTrue(
            log.infoContains("lan forwarder stopped live " + host + ":" + echo.port()),
            "expected stopped transition log after managed service delete");
      }
    }
  }

  private static void skipsNeverShortcutModePausedRoutesAndNonLoopbackUpstreams(
      String host, Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    try (EchoServer neverEcho = new EchoServer();
        EchoServer pausedEcho = new EchoServer();
        EchoServer remoteEcho = new EchoServer();
        EchoServer localEcho = new EchoServer()) {
      SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
      routes.create(
          route(
              "never",
              "http://127.0.0.1:" + neverEcho.port(),
              RouteStatus.ACTIVE,
              ShortcutMode.NEVER));
      routes.create(
          route(
              "paused",
              "http://127.0.0.1:" + pausedEcho.port(),
              RouteStatus.PAUSED,
              ShortcutMode.AUTO));
      routes.create(
          route(
              "remote",
              "http://10.0.0.5:" + remoteEcho.port(),
              RouteStatus.ACTIVE,
              ShortcutMode.AUTO));
      routes.create(
          route(
              "local",
              "http://127.0.0.1:" + localEcho.port(),
              RouteStatus.ACTIVE,
              ShortcutMode.LOCAL_ONLY));
      SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
      for (String service : List.of("never", "paused", "remote", "local")) {
        endpoints.flip(endpoint(service));
      }
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      RecordingLog log = new RecordingLog();
      InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
      try (LanForwarder forwarder = fixture.handler.localForwarder(enumerator, log)) {
        forwarder.tick();

        assertEquals(1, forwarder.bindingCount());
        assertEcho(host, localEcho.port(), "local-only");
        assertConnectRefused(host, neverEcho.port());
        assertConnectRefused(host, pausedEcho.port());
        assertConnectRefused(host, remoteEcho.port());
      }
    }
  }

  private static void validatesWiringInputs(String host, Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    RecordingLog log = new RecordingLog();
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.of());
    assertThrows(IllegalArgumentException.class, () -> fixture.handler.localForwarder(null, log));
    assertThrows(
        IllegalArgumentException.class, () -> fixture.handler.localForwarder(enumerator, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ShortcutForwardTargets(
                null, new SqliteRouteDao(fixture.database), fixture.handler.tunnels()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ShortcutForwardTargets(
                new SqliteEndpointDao(fixture.database), null, fixture.handler.tunnels()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ShortcutForwardTargets(
                new SqliteEndpointDao(fixture.database),
                new SqliteRouteDao(fixture.database),
                null));
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final RouterHandler handler;

    Fixture(SqliteCliDatabase database, RouterHandler handler) {
      this.database = database;
      this.handler = handler;
    }
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    applySchema(database);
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
