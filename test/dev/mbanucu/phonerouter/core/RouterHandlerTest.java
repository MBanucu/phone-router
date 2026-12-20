package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.graph.DirectoryGraphFeed;
import dev.mbanucu.phonerouter.core.graph.GraphConnection;
import dev.mbanucu.phonerouter.core.graph.GraphConnectionKind;
import dev.mbanucu.phonerouter.core.graph.GraphNode;
import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.GraphQuota;
import dev.mbanucu.phonerouter.core.graph.GraphQuotaMetric;
import dev.mbanucu.phonerouter.core.graph.GraphState;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.PublishedName;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.trust.TrustBundleEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/** JVM test for the directory request handler. */
public final class RouterHandlerTest {
  public static void main(String[] args) throws Exception {
    healthEndpointReturnsJson();
    unknownPathReturnsNotFound();
    rotateServiceRejectsBlankAndMissingRoutes();
    routeCrudPersistsAndRejectsConflicts();
    publishEndpointWiresGadgetBearerAndPersistsDeclaration();
    graphEndpointServesDirectoryNetworkGraph();
    graphFeedPushesEndpointEventsAndRouteMutations();
    graphFeedPushesPublishedSshServiceAndEndpointLease();
    trustBundleEndpointServesWithoutBearerToken();
    System.out.println("PASS RouterHandlerTest");
  }

  private static void healthEndpointReturnsJson() throws Exception {
    RouterHandler handler = handler();
    Request request = new Request("GET", "/_health", Collections.emptyMap(), new byte[0]);

    Response response = handler.handle(request);

    assertEquals(200, response.status());
    assertEquals("application/json; charset=utf-8", response.headers().get("Content-Type"));
    assertEquals(
        "{\"ok\":true,\"version\":\"1.0\"}", new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void unknownPathReturnsNotFound() throws Exception {
    RouterHandler handler = handler();
    Request request = new Request("GET", "/missing", Collections.emptyMap(), new byte[0]);

    Response response = handler.handle(request);

    assertEquals(404, response.status());
    assertEquals("text/plain; charset=utf-8", response.headers().get("Content-Type"));
    assertEquals("Not Found", new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void rotateServiceRejectsBlankAndMissingRoutes() {
    RouterHandler handler = handler();
    assertThrows(IllegalArgumentException.class, () -> handler.rotateService(" ", 1_000L, 2_000L));
    assertThrows(
        IllegalStateException.class, () -> handler.rotateService("missing", 1_000L, 2_000L));
  }

  private static void routeCrudPersistsAndRejectsConflicts() throws IOException {
    Path directory = Files.createTempDirectory("phone-router-handler-route-crud-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("registry.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      RouterHandler handler = new RouterHandler(database);
      SqliteRouteDao routes = new SqliteRouteDao(database);
      Route herdr = route("herdr", "/herdr", "http://127.0.0.1:7684");

      assertEquals(herdr, handler.createRoute(herdr));
      assertEquals(herdr, routes.findByName("herdr").orElseThrow());
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.createRoute(herdr), "already exists");
      Route duplicatePath = route("other", "/herdr", "http://127.0.0.1:9999");
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.createRoute(duplicatePath), "publicPath");
      Route missing = route("missing", "/missing", "http://127.0.0.1:9998");
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.updateRoute(missing), "not found");

      Route updated = route("herdr", "/herdr", "http://127.0.0.1:9999");
      assertEquals(updated, handler.updateRoute(updated));
      assertEquals(updated, routes.findByName("herdr").orElseThrow());
      Route other = route("other", "/other", "http://127.0.0.1:9997");
      handler.createRoute(other);
      Route pathConflict = route("herdr", "/other", "http://127.0.0.1:9999");
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.updateRoute(pathConflict), "publicPath");

      assertEquals(true, handler.deleteRoute("herdr"));
      assertThrowsMessage(
          IllegalArgumentException.class, () -> handler.updateRoute(updated), "not found");
      assertEquals(false, handler.deleteRoute("herdr"));
      assertEquals(false, routes.findByName("herdr").isPresent());
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void publishEndpointWiresGadgetBearerAndPersistsDeclaration() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-handler-publish-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("registry.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      new SqliteGadgetDao(database)
          .create(
              new Gadget(
                  "laptop-agent", Provider.NIXOS, Optional.of(GadgetToken.hash("publish-token"))));
      RouterHandler handler = new RouterHandler(database);
      String body =
          "{\"action\":\"register\",\"name\":\"site.dir\","
              + "\"origin\":\"127.0.0.1:8080\",\"generation\":1,\"ttlSeconds\":60}";
      Request unauthorized =
          new Request(
              "POST",
              "/_publish",
              Map.of("Content-Type", "application/json"),
              body.getBytes(StandardCharsets.UTF_8));
      assertEquals(401, handler.handle(unauthorized).status());

      Request request =
          new Request(
              "POST",
              "/_publish",
              Map.of(
                  "Authorization", "Bearer publish-token",
                  "Content-Type", "application/json"),
              body.getBytes(StandardCharsets.UTF_8));
      Response response = handler.handle(request);
      assertEquals(200, response.status());
      String responseBody = new String(response.body(), StandardCharsets.UTF_8);
      assertEquals(true, responseBody.contains("\"name\":\"site.dir\""));
      assertEquals(true, responseBody.contains("\"generation\":1"));
      SqlitePublishedNameDao names = new SqlitePublishedNameDao(database);
      PublishedName stored = names.findByName("site.dir").orElseThrow();
      assertEquals("127.0.0.1:8080", stored.origin());
      assertEquals("laptop-agent", stored.gadget());
      assertEquals(
          405,
          handler
              .handle(
                  new Request(
                      "GET",
                      "/_publish",
                      Map.of("Authorization", "Bearer publish-token"),
                      new byte[0]))
              .status());
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void graphEndpointServesDirectoryNetworkGraph() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-handler-graph-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("registry.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      RouterHandler handler = new RouterHandler(database);
      handler.createRoute(route("herdr", "/herdr", "http://127.0.0.1:7684"));
      new SqliteGadgetDao(database)
          .create(new Gadget("nixos-laptop", Provider.NIXOS, Optional.of("hash")));
      long now = System.currentTimeMillis();
      new SqliteEndpointDao(database)
          .flip(
              new Endpoint(
                  "herdr",
                  "nixos-laptop",
                  TunnelProvider.NGROK_DIRECT,
                  TunnelOwner.SERVICE,
                  "https://x.ngrok.app",
                  1L,
                  now - 1_000L,
                  now + 600_000L,
                  EndpointHealth.HEALTHY,
                  now + 300_000L,
                  Optional.empty(),
                  List.of()));
      handler.wireGraphQuota(() ->
          Optional.of(
              new GraphQuota(
                  "oauth",
                  List.of(new GraphQuotaMetric("http_requests", 10L, 20_000L)),
                  Optional.empty())));

      Response response =
          handler.handle(new Request("GET", "/_admin/graph", Collections.emptyMap(), new byte[0]));

      assertEquals(200, response.status());
      assertEquals("application/json; charset=utf-8", response.headers().get("Content-Type"));
      JsonObject body = JsonObject.parse(new String(response.body(), StandardCharsets.UTF_8));
      List<String> nodeIds =
          body.requireObjectList("nodes").stream().map(node -> node.requireString("id")).toList();
      assertEquals(true, nodeIds.contains("device:phone"));
      assertEquals(true, nodeIds.contains("gadget:nixos-laptop"));
      assertEquals(true, nodeIds.contains("route:herdr"));
      assertEquals(true, nodeIds.contains("service:herdr"));
      assertEquals(true, nodeIds.contains("lease:herdr:1"));
      assertEquals(true, nodeIds.contains("provider:ngrok-direct"));
      assertEquals(true, nodeIds.contains("process:herdr"));
      List<String> connectionIds =
          body.requireObjectList("connections").stream()
              .map(connection -> connection.requireString("id"))
              .toList();
      assertEquals(true, connectionIds.contains("conn:agent:nixos-laptop"));
      assertEquals(true, connectionIds.contains("conn:resolve:herdr"));
      assertEquals(true, connectionIds.contains("conn:tunnel:herdr:1"));
      JsonObject tunnel =
          body.requireObjectList("connections").stream()
              .filter(connection -> connection.requireString("id").equals("conn:tunnel:herdr:1"))
              .findFirst()
              .orElseThrow();
      JsonObject quota = JsonObject.of(tunnel.optionalObject("quota"));
      assertEquals("oauth", quota.requireString("source"));
      NetworkGraph snapshot = handler.networkGraph();
      assertEquals(
          true,
          snapshot.connections().stream()
              .anyMatch(connection ->
                  connection.kind() == GraphConnectionKind.TUNNEL
                      && connection.protocol().equals("https")));
      Response wrongMethod =
          handler.handle(new Request("POST", "/_admin/graph", Collections.emptyMap(), new byte[0]));
      assertEquals(405, wrongMethod.status());
      assertEquals("GET", wrongMethod.headers().get("Allow"));
      GraphNode service = node(snapshot, "service:herdr");
      assertEquals(GraphNodeKind.SERVICE, service.kind());
      assertEquals(EndpointHealth.HEALTHY, service.health());
      GraphNode device = node(snapshot, "device:phone");
      assertEquals(GraphNodeKind.DEVICE, device.kind());
      GraphConnection snapshotTunnel = connection(snapshot, "conn:tunnel:herdr:1");
      assertEquals(GraphConnectionKind.TUNNEL, snapshotTunnel.kind());
      assertEquals("oauth", snapshotTunnel.quota().orElseThrow().source());
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void graphFeedPushesEndpointEventsAndRouteMutations() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-handler-graph-feed-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("registry.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      RouterHandler handler = new RouterHandler(database);
      List<Optional<NetworkGraph>> updates = new ArrayList<>();
      DirectoryGraphFeed.Subscription subscription = handler.graphFeed().observe(updates::add);

      handler.createRoute(route("herdr", "/herdr", "http://127.0.0.1:7684"));

      assertEquals(1, updates.size());
      assertEquals(
          true,
          updates.get(0).orElseThrow().nodes().stream()
              .anyMatch(node -> node.id().equals("route:herdr")));

      handler.networkGraph();
      assertEquals(1, updates.size());

      long now = System.currentTimeMillis();
      new SqliteGadgetDao(database)
          .create(new Gadget("nixos-laptop", Provider.NIXOS, Optional.of("hash")));
      handler
          .agents()
          .endpoints()
          .flip(
              new Endpoint(
                  "herdr",
                  "nixos-laptop",
                  TunnelProvider.NGROK_DIRECT,
                  TunnelOwner.SERVICE,
                  "https://x.ngrok.app",
                  1L,
                  now - 1_000L,
                  now + 600_000L,
                  EndpointHealth.HEALTHY,
                  now + 300_000L,
                  Optional.empty(),
                  List.of()));

      assertEquals(2, updates.size());
      assertEquals(
          true,
          updates.get(1).orElseThrow().nodes().stream()
              .anyMatch(node -> node.id().equals("lease:herdr:1")));

      handler.updateRoute(route("herdr", "/herdr", "http://127.0.0.1:9999"));
      handler.deleteRoute("herdr");

      assertEquals(4, updates.size());
      assertEquals(
          false,
          updates.get(3).orElseThrow().nodes().stream()
              .anyMatch(node -> node.id().equals("route:herdr")));
      subscription.close();
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void graphFeedPushesPublishedSshServiceAndEndpointLease() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-handler-graph-ssh-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("registry.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      new SqliteGadgetDao(database)
          .create(
              new Gadget(
                  "phone-herdr", Provider.TERMUX, Optional.of(GadgetToken.hash("publish-token"))));
      RouterHandler handler = new RouterHandler(database);
      List<Optional<NetworkGraph>> updates = new ArrayList<>();
      DirectoryGraphFeed.Subscription subscription = handler.graphFeed().observe(updates::add);
      String body =
          "{\"action\":\"register\",\"name\":\"ssh.dir\","
              + "\"origin\":\"127.0.0.1:8022\",\"generation\":1,\"ttlSeconds\":60}";
      Request register =
          new Request(
              "POST",
              "/_publish",
              Map.of(
                  "Authorization", "Bearer publish-token",
                  "Content-Type", "application/json"),
              body.getBytes(StandardCharsets.UTF_8));

      assertEquals(200, handler.handle(register).status());

      assertEquals(1, updates.size());
      NetworkGraph published = updates.get(0).orElseThrow();
      assertEquals(GraphNodeKind.SERVICE, node(published, "service:ssh.dir").kind());
      assertEquals("sshd", node(published, "process:ssh.dir").label());
      assertEquals(
          "SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso",
          node(published, "service:ssh.dir").attributes().stream()
              .filter(attribute -> attribute.name().equals("hostKeyFingerprint"))
              .findFirst()
              .orElseThrow()
              .value());
      assertEquals("ssh", connection(published, "conn:resolve:ssh.dir").protocol());
      assertEquals("ssh", connection(published, "conn:upstream:ssh.dir").protocol());

      long now = System.currentTimeMillis();
      handler
          .agents()
          .endpoints()
          .flip(
              new Endpoint(
                  "ssh.dir",
                  "phone-herdr",
                  TunnelProvider.PINGGY,
                  TunnelOwner.SERVICE,
                  "tcp://pinggy.example:2222",
                  1L,
                  now - 1_000L,
                  now + 600_000L,
                  EndpointHealth.HEALTHY,
                  now + 300_000L,
                  Optional.empty(),
                  List.of()));

      assertEquals(2, updates.size());
      NetworkGraph leased = updates.get(1).orElseThrow();
      assertEquals(GraphNodeKind.LEASE, node(leased, "lease:ssh.dir:1").kind());
      assertEquals(GraphNodeKind.PROVIDER, node(leased, "provider:pinggy").kind());
      assertEquals(GraphState.ACTIVE, node(leased, "process:ssh.dir").state());
      assertEquals(EndpointHealth.HEALTHY, node(leased, "process:ssh.dir").health());
      assertEquals(1L, node(leased, "process:ssh.dir").generation().orElseThrow());
      assertEquals("tcp", connection(leased, "conn:lease:ssh.dir").protocol());
      assertEquals("tcp", connection(leased, "conn:tunnel:ssh.dir:1").protocol());
      subscription.close();
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void trustBundleEndpointServesWithoutBearerToken() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-handler-trust-test");
    try {
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("registry.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, Collections.emptyList());
      }
      byte[] bundle = trustBundleBytes();
      Path bundleFile = directory.resolve("bundle.json");
      Files.write(bundleFile, bundle);
      RouterHandler handler =
          new RouterHandler(
              database,
              token -> false,
              new TunnelProviderRegistry(),
              new TrustBundleEndpoint(bundleFile));

      Response response =
          handler.handle(new Request("GET", "/_trust/bundle", Collections.emptyMap(), new byte[0]));
      assertEquals(200, response.status());
      assertEquals("application/json", response.headers().get("Content-Type"));
      assertEquals("no-cache", response.headers().get("Cache-Control"));
      assertEquals("\"" + sha256Hex(bundle) + "\"", response.headers().get("ETag"));
      assertEquals(true, java.util.Arrays.equals(bundle, response.body()));

      Response head =
          handler.handle(
              new Request("HEAD", "/_trust/bundle", Collections.emptyMap(), new byte[0]));
      assertEquals(200, head.status());
      assertEquals(0, head.body().length);

      Response unknown =
          handler.handle(new Request("GET", "/_trust/other", Collections.emptyMap(), new byte[0]));
      assertEquals(404, unknown.status());
    } finally {
      deleteRecursively(directory);
    }
  }

  private static byte[] trustBundleBytes() {
    String payloadJson =
        "{\"generation\":7,\"signerKeyId\":\"sha256:"
            + "a".repeat(64)
            + "\",\"issuedAt\":\"2026-12-19T12:00:00Z\",\"notBefore\":\"2026-12-19T12:05:00Z\","
            + "\"expiresAt\":\"2026-12-20T12:05:00Z\",\"cas\":[],\"revokedCaFingerprints\":[]}";
    String payload =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
    String spki = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {1, 2, 3});
    String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {4, 5, 6});
    String body =
        "{\"schema\":\"phone-router.trust-bundle.v1\",\"signer\":{\"algorithm\":\"ES256\","
            + "\"publicKeySpki\":\""
            + spki
            + "\"},\"payload\":\""
            + payload
            + "\",\"signature\":\""
            + signature
            + "\"}";
    return body.getBytes(StandardCharsets.UTF_8);
  }

  private static String sha256Hex(byte[] bytes) throws Exception {
    StringBuilder hex = new StringBuilder();
    for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }

  private static Route route(String name, String publicPath, String upstream) {
    return new Route(
        name,
        Provider.TERMUX,
        Protocol.WEBSITE,
        publicPath,
        upstream,
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.PINGGY,
        ResolutionMode.REDIRECT,
        TunnelOwner.SERVICE,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "herdr via ttyd");
  }

  private static GraphNode node(NetworkGraph graph, String id) {
    for (GraphNode node : graph.nodes()) {
      if (node.id().equals(id)) {
        return node;
      }
    }
    throw new AssertionError("missing graph node: " + id);
  }

  private static GraphConnection connection(NetworkGraph graph, String id) {
    for (GraphConnection connection : graph.connections()) {
      if (connection.id().equals(id)) {
        return connection;
      }
    }
    throw new AssertionError("missing graph connection: " + id);
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static <T extends RuntimeException> void assertThrowsMessage(
      Class<T> type, Runnable action, String expectedPart) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        if (error.getMessage() == null || !error.getMessage().contains(expectedPart)) {
          throw new AssertionError(
              "expected message containing <" + expectedPart + "> but was " + error, error);
        }
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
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

  private static RouterHandler handler() {
    SqlDatabase unusedDatabase =
        new SqlDatabase() {
          @Override
          public int execute(String sql, List<String> arguments) {
            throw new AssertionError("unexpected SQL");
          }

          @Override
          public List<SqlRow> query(String sql, List<String> arguments) {
            return List.of();
          }

          @Override
          public <T> T transaction(Supplier<T> work) {
            throw new AssertionError("unexpected SQL");
          }
        };
    return new RouterHandler(unusedDatabase);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
