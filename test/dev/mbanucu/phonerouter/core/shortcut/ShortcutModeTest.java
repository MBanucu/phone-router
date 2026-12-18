package dev.mbanucu.phonerouter.core.shortcut;

import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.EchoServer;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.RecordingLog;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.applySchema;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertConnectRefused;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertEcho;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertFalse;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertTrue;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.freePort;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.httpGet;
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

/** JVM matrix tests for shortcutMode auto/never/local-only enforcement on every surface. */
public final class ShortcutModeTest {
  private static final String TOKEN = "shortcut-mode-token";
  private static final String PUBLIC_ENDPOINT = "https://herdr.example";
  private static final String LOCAL_ADDRESS = "192.168.43.10:7681";

  public static void main(String[] args) throws Exception {
    String host = privateBindableAddress();
    Path directory = Files.createTempDirectory("phone-router-shortcut-mode-test");
    try {
      matrixResolveAndRedirect(directory.resolve("resolve.db"));
      matrixTunnelStart(directory.resolve("tunnel.db"));
      matrixForwarder(host, directory.resolve("forwarder.db"));
      matrixLanDirectory(host, directory.resolve("lan.db"));
      matrixMdnsCandidates(directory.resolve("mdns.db"));
      runtimeFlipAutoToNeverWithdrawsLocalExposure(host, directory.resolve("flip-never.db"));
      runtimeFlipLocalOnlyStopsTunnel(directory.resolve("flip-local.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS ShortcutModeTest");
  }

  private static void matrixResolveAndRedirect(Path databaseFile) throws Exception {
    for (ShortcutMode mode : ShortcutMode.values()) {
      Fixture fixture = fixture(Path.of(databaseFile + "." + mode.wireValue()));
      SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
      routes.create(route("herdr", "http://127.0.0.1:7681", RouteStatus.ACTIVE, mode));
      SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
      endpoints.flip(endpoint("herdr", List.of(LOCAL_CANDIDATE, TUNNEL_CANDIDATE)));

      Response authorized = send(fixture.handler, "GET", "/_resolve/herdr", TOKEN);
      String authorizedBody = bodyText(authorized);
      boolean publicShown = mode != ShortcutMode.LOCAL_ONLY;
      boolean localShown = mode != ShortcutMode.NEVER;
      assertEquals(200, authorized.status());
      assertEquals(publicShown, authorizedBody.contains(PUBLIC_ENDPOINT), mode + " public");
      assertEquals(localShown, authorizedBody.contains(LOCAL_ADDRESS), mode + " local");

      Response unauthorized = send(fixture.handler, "GET", "/_resolve/herdr", null);
      String unauthorizedBody = bodyText(unauthorized);
      if (mode == ShortcutMode.LOCAL_ONLY) {
        assertEquals(404, unauthorized.status(), "local-only unauthorized must fail closed");
      } else {
        assertEquals(200, unauthorized.status());
        assertEquals(publicShown, unauthorizedBody.contains(PUBLIC_ENDPOINT), mode + " public");
      }
      assertFalse(unauthorizedBody.contains(LOCAL_ADDRESS), mode + " unauthorized local");

      Response redirect = send(fixture.handler, "GET", "/herdr", null);
      assertEquals(
          mode == ShortcutMode.LOCAL_ONLY ? 404 : 302, redirect.status(), mode + " redirect");
    }
  }

  private static void matrixTunnelStart(Path databaseFile) throws Exception {
    for (ShortcutMode mode : ShortcutMode.values()) {
      Path file = Path.of(databaseFile + "." + mode.wireValue());
      Fixture fixture = fixture(file);
      new SqliteRouteDao(fixture.database)
          .create(route("live", "http://127.0.0.1:8080", RouteStatus.ACTIVE, mode));

      Response created =
          sendBody(fixture.handler, "POST", "/_admin/services", managed("live", 8080).toJson());

      if (mode == ShortcutMode.LOCAL_ONLY) {
        assertEquals(502, created.status(), "local-only must not start a tunnel");
        assertEquals(0, fixture.plugin.startedPort());
        assertEquals(
            Optional.empty(), new SqliteEndpointDao(fixture.database).findByService("live"));
      } else {
        assertEquals(201, created.status(), mode + " may start a tunnel: " + bodyText(created));
        assertEquals(8080, fixture.plugin.startedPort());
      }
    }
  }

  private static void matrixForwarder(String host, Path databaseFile) throws Exception {
    try (EchoServer echo = new EchoServer()) {
      for (ShortcutMode mode : ShortcutMode.values()) {
        Fixture fixture = fixture(Path.of(databaseFile + "." + mode.wireValue()));
        SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
        routes.create(route("herdr", "http://127.0.0.1:" + echo.port(), RouteStatus.ACTIVE, mode));
        new SqliteEndpointDao(fixture.database).flip(endpoint("herdr", List.of(TUNNEL_CANDIDATE)));
        List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
        snapshots.add(snapshot("swlan0", true, host));
        InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
        try (LanForwarder forwarder =
            fixture.handler.localForwarder(enumerator, new RecordingLog())) {
          forwarder.tick();
          if (mode == ShortcutMode.NEVER) {
            assertEquals(0, forwarder.bindingCount(), "never must not forward");
            assertConnectRefused(host, echo.port());
          } else {
            assertEquals(1, forwarder.bindingCount(), mode + " forwards");
            assertEcho(host, echo.port(), "shortcut-mode");
          }
        }
      }
    }
  }

  private static void matrixLanDirectory(String host, Path databaseFile) throws Exception {
    for (ShortcutMode mode : ShortcutMode.values()) {
      Fixture fixture = fixture(Path.of(databaseFile + "." + mode.wireValue()));
      SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
      routes.create(route("herdr", "http://127.0.0.1:7681", RouteStatus.ACTIVE, mode));
      new SqliteEndpointDao(fixture.database)
          .flip(endpoint("herdr", List.of(LOCAL_CANDIDATE, TUNNEL_CANDIDATE)));
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
      int port = freePort(host);
      LanDirectoryConfig config = new LanDirectoryConfig(port, fixture.handler, new RecordingLog());
      try (LanDirectoryServer directory = fixture.handler.lanDirectory(enumerator, config)) {
        directory.tick();

        Map<String, String> auth = Map.of("Authorization", "Bearer " + TOKEN);
        var listing = httpGet(host, port, "/_admin/routes", auth);
        assertEquals(200, listing.status());
        assertEquals(
            mode != ShortcutMode.NEVER,
            listing.body().contains("\"shortcutMode\":\"" + mode.wireValue() + "\""),
            mode + " LAN listing");

        var resolved = httpGet(host, port, "/_resolve/herdr", auth);
        if (mode == ShortcutMode.NEVER) {
          assertEquals(404, resolved.status(), "never must not be exposed on LAN");
        } else {
          assertEquals(200, resolved.status(), mode + " LAN resolve");
        }
      }
    }
  }

  private static void matrixMdnsCandidates(Path databaseFile) throws Exception {
    for (ShortcutMode mode : ShortcutMode.values()) {
      Fixture fixture = fixture(Path.of(databaseFile + "." + mode.wireValue()));
      new SqliteRouteDao(fixture.database)
          .create(route("herdr", "http://127.0.0.1:7681", RouteStatus.ACTIVE, mode));
      new SqliteEndpointDao(fixture.database).flip(endpoint("herdr", List.of(TUNNEL_CANDIDATE)));
      CandidateSourceRegistry sources = new CandidateSourceRegistry();
      sources.register(new MdnsCandidateSource(() -> List.of("phone.local")));
      CandidatePublicationLoop loop = fixture.handler.candidatePublication(sources);
      long now = System.currentTimeMillis();

      loop.tick(now);

      String body = bodyText(send(fixture.handler, "GET", "/_resolve/herdr", TOKEN));
      assertEquals(
          mode != ShortcutMode.NEVER, body.contains("phone.local:7681"), mode + " mDNS candidate");
    }
  }

  private static void runtimeFlipAutoToNeverWithdrawsLocalExposure(String host, Path databaseFile)
      throws Exception {
    try (EchoServer echo = new EchoServer()) {
      Fixture fixture = fixture(databaseFile);
      SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
      Route autoRoute =
          route("herdr", "http://127.0.0.1:" + echo.port(), RouteStatus.ACTIVE, ShortcutMode.AUTO);
      routes.create(autoRoute);
      SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
      endpoints.flip(endpoint("herdr", List.of(TUNNEL_CANDIDATE)));
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
      snapshots.add(snapshot("swlan0", true, host));
      InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
      CandidateSourceRegistry sources = new CandidateSourceRegistry();
      sources.register(new MdnsCandidateSource(() -> List.of("phone.local")));
      sources.register(new InterfaceCandidateSource(NetworkAddresses.from(enumerator)));
      CandidatePublicationLoop loop = fixture.handler.candidatePublication(sources);
      long now = System.currentTimeMillis();
      loop.tick(now);
      try (LanForwarder forwarder =
          fixture.handler.localForwarder(enumerator, new RecordingLog())) {
        forwarder.tick();
        assertEquals(1, forwarder.bindingCount());
        String before = bodyText(send(fixture.handler, "GET", "/_resolve/herdr", TOKEN));
        String hotspotAddress = host + ":" + echo.port();
        assertTrue(before.contains(hotspotAddress), "auto publishes local candidate");
        assertTrue(before.contains("phone.local:" + echo.port()), "auto publishes mDNS candidate");

        routes.update(withShortcutMode(autoRoute, ShortcutMode.NEVER));
        loop.tick(now + 1_000L);
        forwarder.tick();

        Endpoint after = endpoints.findByService("herdr").orElseThrow();
        assertTrue(
            after.candidates().stream().noneMatch(candidate -> candidate.kind().isLocal()),
            "auto->never must withdraw every local candidate");
        assertEquals(0, forwarder.bindingCount(), "auto->never must stop forwarder");
        String body = bodyText(send(fixture.handler, "GET", "/_resolve/herdr", TOKEN));
        assertFalse(body.contains(hotspotAddress), "never hides local candidate");
        assertFalse(body.contains("phone.local:" + echo.port()), "never removes mDNS candidate");
        assertTrue(body.contains(PUBLIC_ENDPOINT), "never keeps public endpoint");
      }
    }
  }

  private static void runtimeFlipLocalOnlyStopsTunnel(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
    Route autoRoute = route("live", "http://127.0.0.1:8080", RouteStatus.ACTIVE, ShortcutMode.AUTO);
    routes.create(autoRoute);
    ManagedService service = managed("live", 8080);
    fixture.handler.tunnels().start(service);
    assertEquals(8080, fixture.plugin.startedPort());
    CandidatePublicationLoop loop =
        fixture.handler.candidatePublication(
            ShortcutCandidateSources.system(new InterfaceEnumerator(() -> List.of())));

    routes.update(withShortcutMode(autoRoute, ShortcutMode.LOCAL_ONLY));
    loop.tick(System.currentTimeMillis());

    assertEquals(1, fixture.plugin.stopCount(), "local-only must stop the running tunnel");
    assertEquals(List.of(), fixture.handler.tunnels().activeServices());
    assertEquals(Optional.empty(), new SqliteEndpointDao(fixture.database).findByService("live"));
  }

  private static Route withShortcutMode(Route route, ShortcutMode mode) {
    return new Route(
        route.name(),
        route.provider(),
        route.protocol(),
        route.publicPath(),
        route.upstream(),
        route.auth(),
        route.status(),
        route.tunnelProvider(),
        route.resolution(),
        route.tunnelOwner(),
        route.updateMode(),
        route.handoverMode(),
        mode,
        route.notes());
  }

  private static final Candidate LOCAL_CANDIDATE =
      new Candidate(CandidateKind.HOTSPOT, LOCAL_ADDRESS, 3600, 4_000_003_600_000L);
  private static final Candidate TUNNEL_CANDIDATE =
      new Candidate(CandidateKind.TUNNEL, PUBLIC_ENDPOINT, 3600, 4_000_003_600_000L);

  private static final class Fixture {
    final SqliteCliDatabase database;
    final RouterHandler handler;
    final FakePlugin plugin;

    Fixture(SqliteCliDatabase database, RouterHandler handler, FakePlugin plugin) {
      this.database = database;
      this.handler = handler;
      this.plugin = plugin;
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
    return new Fixture(database, handler, plugin);
  }

  private static Route route(String name, String upstream, RouteStatus status, ShortcutMode mode) {
    return new Route(
        name,
        Provider.TERMUX,
        Protocol.HTTP_API,
        "/" + name,
        upstream,
        AuthMode.PER_SERVICE_TOKEN,
        status,
        TunnelProvider.AUTO,
        ResolutionMode.REDIRECT,
        TunnelOwner.SERVICE,
        UpdateMode.PULL_ONLY,
        HandoverMode.IMMEDIATE,
        mode,
        "");
  }

  private static Endpoint endpoint(String service, List<Candidate> candidates) {
    long now = System.currentTimeMillis();
    long expiresAt = now + 3_600_000L;
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        PUBLIC_ENDPOINT,
        1,
        now,
        expiresAt,
        EndpointHealth.HEALTHY,
        expiresAt,
        Optional.empty(),
        candidates.stream()
            .map(candidate ->
                new Candidate(candidate.kind(), candidate.address(), candidate.ttl(), expiresAt))
            .toList());
  }

  private static ManagedService managed(String name, int port) {
    return new ManagedService(
        name,
        port,
        new ProviderStrategy(
            List.of(TunnelProvider.CLOUDFLARE_QUICK),
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false)));
  }

  private static Response send(RouterHandler handler, String method, String target, String token)
      throws Exception {
    Map<String, String> headers =
        token == null ? Collections.emptyMap() : Map.of("Authorization", "Bearer " + token);
    return handler.handle(new Request(method, target, headers, new byte[0]));
  }

  private static Response sendBody(RouterHandler handler, String method, String target, String body)
      throws Exception {
    return handler.handle(
        new Request(
            method,
            target,
            Map.of("Content-Type", "application/json"),
            body.getBytes(StandardCharsets.UTF_8)));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void assertEquals(Object expected, Object actual) {
    assertEquals(expected, actual, null);
  }

  private static void assertEquals(Object expected, Object actual, String message) {
    if (!expected.equals(actual)) {
      String prefix = message == null ? "" : message + ": ";
      throw new AssertionError(prefix + "expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static final class FakePlugin implements TunnelProviderPlugin {
    private int startedPort;
    private int stopCount;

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
      startedPort = localPort;
      return new TunnelEndpoint(TunnelProvider.CLOUDFLARE_QUICK, PUBLIC_ENDPOINT, Optional.empty());
    }

    @Override
    public EndpointHealth health() {
      return EndpointHealth.HEALTHY;
    }

    @Override
    public void stop() {
      stopCount++;
    }

    int startedPort() {
      return startedPort;
    }

    int stopCount() {
      return stopCount;
    }
  }
}
