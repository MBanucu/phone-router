package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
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
import dev.mbanucu.phonerouter.core.tunnel.AddressShape;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderQuota;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.RunnerRequirement;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.TunnelHealthProbe;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderPlugin;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import dev.mbanucu.phonerouter.core.tunnel.TunnelSupervisor;
import java.io.IOException;
import java.net.InetAddress;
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

/** JVM wiring test: RouterService's 1s tick publishes shortcut candidates into resolve output. */
public final class CandidatePublicationWiringTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long ENDPOINT_EXPIRES_AT = NOW + 3_600_000L;
  private static final String TOKEN = "wiring-token";
  private static final Candidate TUNNEL =
      new Candidate(CandidateKind.TUNNEL, "https://herdr.example", 3600, ENDPOINT_EXPIRES_AT);

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-candidate-wiring-test");
    try {
      routerTickPublishesManagedServiceCandidatesIntoResolve(directory.resolve("managed.db"));
      routerTickPublishesRegisteredRouteCandidatesAndThrottlesResync(
          directory.resolve("registered.db"));
      tickSweepsExpiredCandidatesBetweenSyncs(directory.resolve("sweep.db"));
      loopWithdrawsPublishedCandidatesOnManagedServiceStop(directory.resolve("stop.db"));
      validatesConstructorInputs(directory.resolve("validation.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS CandidatePublicationWiringTest");
  }

  private static void routerTickPublishesManagedServiceCandidatesIntoResolve(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    fixture.snapshots.add(snapshot("rndis0", true, "192.168.42.1"));
    CandidatePublicationLoop loop =
        fixture.handler.candidatePublication(ShortcutCandidateSources.system(fixture.enumerator));

    assertEquals(
        201,
        send(fixture.handler, "POST", "/_admin/services", managed("live", 8080).toJson()).status());
    assertEquals(List.of(), candidateKinds(resolve(fixture.handler, "live", TOKEN)));

    loop.tick(NOW);

    JsonObject resolved = resolve(fixture.handler, "live", TOKEN);
    assertEquals(1L, resolved.requireLong("generation"));
    assertEquals(List.of("hotspot", "usb"), candidateKinds(resolved));
    JsonObject hotspot = resolved.requireObjectList("candidates").get(0);
    assertEquals("192.168.43.10:8080", hotspot.requireString("address"));
    assertEquals(30L, hotspot.requireLong("ttl"));
    assertEquals(NOW + 30_000L, hotspot.requireLong("expiresAt"));
    assertEquals(
        "192.168.42.1:8080",
        resolved.requireObjectList("candidates").get(1).requireString("address"));
    assertEquals(List.of(), candidateKinds(resolve(fixture.handler, "live", null)));

    assertEquals(204, send(fixture.handler, "DELETE", "/_admin/services/live", "").status());
    assertNull(resolve(fixture.handler, "live", TOKEN));
  }

  private static void routerTickPublishesRegisteredRouteCandidatesAndThrottlesResync(
      Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    fixture.snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
    routes.create(route("herdr", "http://127.0.0.1:7681"));
    routes.create(route("remote", "http://10.0.0.5:9000"));
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    endpoints.flip(endpoint("herdr", List.of(TUNNEL)));
    endpoints.flip(endpoint("remote", List.of(TUNNEL)));
    CandidatePublicationLoop loop =
        fixture.handler.candidatePublication(ShortcutCandidateSources.system(fixture.enumerator));

    loop.tick(NOW);

    assertEquals(
        List.of("hotspot", "tunnel"), candidateKinds(resolve(fixture.handler, "herdr", TOKEN)));
    assertEquals(
        "192.168.43.10:7681",
        resolve(fixture.handler, "herdr", TOKEN)
            .requireObjectList("candidates")
            .get(0)
            .requireString("address"));
    assertEquals(List.of("tunnel"), candidateKinds(resolve(fixture.handler, "remote", TOKEN)));

    fixture.snapshots.clear();
    loop.tick(NOW + 1_000L);
    assertEquals(
        List.of("hotspot", "tunnel"), candidateKinds(resolve(fixture.handler, "herdr", TOKEN)));

    loop.tick(NOW + 5_000L);
    assertEquals(List.of("tunnel"), candidateKinds(resolve(fixture.handler, "herdr", TOKEN)));
  }

  private static void tickSweepsExpiredCandidatesBetweenSyncs(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    endpoints.flip(
        endpoint(
            "notes",
            List.of(
                new Candidate(CandidateKind.HOTSPOT, "192.168.43.10:9000", 30, NOW + 500L),
                TUNNEL)));
    CandidatePublicationLoop loop =
        fixture.handler.candidatePublication(ShortcutCandidateSources.system(fixture.enumerator));

    loop.tick(NOW);
    assertEquals(
        List.of("hotspot", "tunnel"), candidateKinds(resolve(fixture.handler, "notes", TOKEN)));

    loop.tick(NOW + 1_000L);
    assertEquals(List.of("tunnel"), candidateKinds(resolve(fixture.handler, "notes", TOKEN)));
  }

  private static void loopWithdrawsPublishedCandidatesOnManagedServiceStop(Path databaseFile)
      throws Exception {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    applySchema(database);
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    CandidatePublisher candidatePublisher =
        new CandidatePublisher(ShortcutCandidateSources.system(enumerator));
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    FakePlugin plugin = new FakePlugin();
    TunnelProviderRegistry registry = new TunnelProviderRegistry();
    registry.register(plugin);
    ProviderSelector selector =
        new ProviderSelector(registry, ProviderQuota.allAvailable(), new SqliteAuditDao(database));
    TunnelSupervisor supervisor =
        new TunnelSupervisor(registry, selector, endpoints, () -> NOW, address -> true);
    CandidatePublicationLoop loop =
        new CandidatePublicationLoop(
            new EndpointCandidatePublisher(endpoints, candidatePublisher),
            endpoints,
            new SqliteRouteDao(database),
            supervisor,
            () -> NOW);
    supervisor.start(managed("live", 8080));

    loop.tick(NOW);

    assertEquals(
        List.of("hotspot"),
        endpoints.findByService("live").orElseThrow().candidates().stream()
            .map(candidate -> candidate.kind().wireValue())
            .toList());
    assertEquals(
        List.of("hotspot"),
        candidatePublisher.candidates("live", NOW).stream()
            .map(candidate -> candidate.kind().wireValue())
            .toList());

    supervisor.stop("live");

    assertEquals(Optional.empty(), endpoints.findByService("live"));
    assertEquals(List.of(), candidatePublisher.candidates("live", NOW));
  }

  private static void validatesConstructorInputs(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    SqliteRouteDao routes = new SqliteRouteDao(fixture.database);
    CandidatePublisher candidatePublisher =
        new CandidatePublisher(ShortcutCandidateSources.system(fixture.enumerator));
    EndpointCandidatePublisher publisher =
        new EndpointCandidatePublisher(endpoints, candidatePublisher);
    TunnelSupervisor supervisor = fixture.handler.tunnels();

    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidatePublicationLoop(null, endpoints, routes, supervisor));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidatePublicationLoop(publisher, null, routes, supervisor));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidatePublicationLoop(publisher, endpoints, null, supervisor));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidatePublicationLoop(publisher, endpoints, routes, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new CandidatePublicationLoop(publisher, endpoints, routes, supervisor, null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new CandidatePublicationLoop(publisher, endpoints, routes, supervisor, () -> NOW, 0L));
    CandidatePublicationLoop loop =
        new CandidatePublicationLoop(publisher, endpoints, routes, supervisor, () -> NOW, 5_000L);
    assertThrows(IllegalArgumentException.class, () -> loop.tick(-1));
    assertThrows(IllegalArgumentException.class, () -> loop.withdraw("bad/service", NOW));
    assertThrows(IllegalArgumentException.class, () -> loop.withdraw("herdr", -1));
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    final InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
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

  private static Endpoint endpoint(String service, List<Candidate> candidates) {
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
        candidates);
  }

  private static Route route(String name, String upstream) {
    return new Route(
        name,
        Provider.TERMUX,
        Protocol.HTTP_API,
        "/" + name,
        upstream,
        AuthMode.PER_SERVICE_TOKEN,
        RouteStatus.ACTIVE,
        TunnelProvider.AUTO,
        ResolutionMode.DIRECTORY,
        TunnelOwner.SERVICE,
        UpdateMode.PULL_ONLY,
        HandoverMode.IMMEDIATE,
        ShortcutMode.AUTO,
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

  private static InterfaceEnumerator.InterfaceSnapshot snapshot(
      String name, boolean up, String... addresses) throws IOException {
    List<InetAddress> parsed = new ArrayList<>();
    for (String address : addresses) {
      parsed.add(InetAddress.getByName(address));
    }
    return new InterfaceEnumerator.InterfaceSnapshot(name, up, parsed);
  }

  private static JsonObject resolve(RouterHandler handler, String service, String token)
      throws Exception {
    Map<String, String> headers =
        token == null ? Collections.emptyMap() : Map.of("Authorization", "Bearer " + token);
    Response response =
        handler.handle(new Request("GET", "/_resolve/" + service, headers, new byte[0]));
    return response.status() == 200
        ? JsonObject.parse(new String(response.body(), StandardCharsets.UTF_8))
        : null;
  }

  private static List<String> candidateKinds(JsonObject resolve) {
    return resolve.requireObjectList("candidates").stream()
        .map(candidate -> candidate.requireString("kind"))
        .toList();
  }

  private static Response send(RouterHandler handler, String method, String target, String body)
      throws Exception {
    Map<String, String> headers =
        body.isEmpty() ? Collections.emptyMap() : Map.of("Content-Type", "application/json");
    return handler.handle(
        new Request(method, target, headers, body.getBytes(StandardCharsets.UTF_8)));
  }

  private static void applySchema(SqliteCliDatabase database) {
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
  }

  private static final class FakePlugin implements TunnelProviderPlugin {
    private int startedPort;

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

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertNull(Object value) {
    if (value != null) {
      throw new AssertionError("expected null but was <" + value + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
