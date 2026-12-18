package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.auth.BrowserAuth;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.LoginPage;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Leak-matrix tests for admin endpoints, login, error messages and agent errors. */
public final class PrivateAddressSurfaceTest {
  private static final long NOW = 4_000_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;
  private static final String DIRECTORY_TOKEN = "directory-secret";
  private static final List<String> PRIVATE_VALUES =
      List.of("127.0.0.1:7681", "192.168.43.10:7681", "10.0.0.5:7681", "10.0.0.9:9999");

  public static void main(String[] args) throws Exception {
    serializersRoutePrivateViewsThroughPrivacyPolicy();
    Path directory = Files.createTempDirectory("phone-router-private-surface-test");
    try {
      adminRequiresDirectoryTokenAndShowsFullViewToDirectory(directory.resolve("admin.db"));
      loginPageAndErrorsNeverDisclosePrivatePaths(directory.resolve("login.db"));
      agentForeignOwnerErrorNeverDisclosesPrivatePaths(directory.resolve("agent.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS PrivateAddressSurfaceTest");
  }

  private static void serializersRoutePrivateViewsThroughPrivacyPolicy() throws IOException {
    String event =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/core/events/EndpointEvent.java"));
    assertContains(event, "AddressPrivacy.withoutLocalCandidates");
    assertContains(event, "AddressPrivacy.withoutLocalFallback");
    assertContains(event, "publicJson()");

    String webhook =
        Files.readString(
            Path.of("app/src/dev/mbanucu/phonerouter/core/webhook/WebhookNotifier.java"));
    assertContains(webhook, "event.publicJson()");
    assertNotContains(webhook, "event.toJson()", "WebhookNotifier");

    String resolution =
        Files.readString(
            Path.of("app/src/dev/mbanucu/phonerouter/core/resolution/ResolutionRoutes.java"));
    assertContains(resolution, "AddressPrivacy.isLocalAddress");
    assertContains(resolution, "AddressPrivacy.withoutLocalCandidates");
    assertContains(resolution, "AddressPrivacy.withoutLocalFallback");

    String redirect =
        Files.readString(
            Path.of("app/src/dev/mbanucu/phonerouter/core/resolution/RedirectRoutes.java"));
    assertContains(redirect, "AddressPrivacy.isLocalAddress");

    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));
    assertContains(
        service, "new RouterHandler(database, directoryVerifier, tunnelProviders(), sessions)");
  }

  private static void adminRequiresDirectoryTokenAndShowsFullViewToDirectory(Path databaseFile)
      throws Exception {
    Fixture fixture = new Fixture(databaseFile);
    for (String target :
        List.of("/_admin/export", "/_admin/routes", "/_admin/audit", "/_admin/services")) {
      Response anon = fixture.chain.send("GET", target, Map.of());
      assertEquals(401, anon.status());
      assertNoPrivate(bodyText(anon), "anon " + target);

      Response other = fixture.chain.send("GET", target, bearer(fixture.otherToken));
      assertEquals(401, other.status());
      assertNoPrivate(bodyText(other), "gadget-other " + target);
    }

    Response exported = fixture.chain.send("GET", "/_admin/export", bearer(DIRECTORY_TOKEN));
    assertEquals(200, exported.status());
    String body = bodyText(exported);
    for (String privateValue : PRIVATE_VALUES) {
      assertContains(body, privateValue);
    }

    Response revoked =
        fixture.chain.send("POST", "/_admin/gadgets/phone-agent/revoke", bearer(DIRECTORY_TOKEN));
    assertEquals(200, revoked.status());
    String revokedBody = bodyText(revoked);
    assertNotContains(revokedBody, "tokenHash", "gadget response");
    assertNoPrivate(revokedBody, "gadget response");
  }

  private static void loginPageAndErrorsNeverDisclosePrivatePaths(Path databaseFile)
      throws Exception {
    Fixture fixture = new Fixture(databaseFile);
    Response login = fixture.chain.send("GET", "/_login", Map.of());
    assertEquals(200, login.status());
    assertNoPrivate(bodyText(login), "login page");

    Response wrong =
        fixture.chain.send(
            "POST",
            "/_login",
            Map.of("Content-Type", "application/x-www-form-urlencoded", "Content-Length", "15"),
            "token=wrong-pw");
    assertEquals(401, wrong.status());
    assertNoPrivate(bodyText(wrong), "wrong login");

    Response unknownResolve = fixture.chain.send("GET", "/_resolve/missing", Map.of());
    assertEquals(404, unknownResolve.status());
    assertNoPrivate(bodyText(unknownResolve), "unknown resolve");

    Response unknownRoute = fixture.chain.send("GET", "/localonly", Map.of());
    assertEquals(404, unknownRoute.status());
    assertNoPrivate(bodyText(unknownRoute), "unknown route");
  }

  private static void agentForeignOwnerErrorNeverDisclosesPrivatePaths(Path databaseFile)
      throws Exception {
    Fixture fixture = new Fixture(databaseFile);
    try (HttpServer server = fixture.server();
        Socket socket = TestWebSocketClient.upgradedSocket(server, "/_agent", fixture.otherToken)) {
      TestWebSocketClient.sendText(
          socket,
          "{\"type\":\"manifest\",\"service\":\"herdr\",\"tunnelOwner\":\"supervised\","
              + "\"prefer\":[],\"constraints\":{},\"upstream\":\"http://127.0.0.1:7681\"}");
      readJson(socket);
      TestWebSocketClient.sendText(
          socket,
          "{\"type\":\"register\",\"service\":\"herdr\",\"provider\":\"cloudflare-quick\","
              + "\"endpoint\":\"http://192.168.43.10:9\",\"expiresAt\":"
              + EXPIRES_AT
              + ",\"candidates\":[{\"kind\":\"loopback\",\"address\":\"127.0.0.1:7681\","
              + "\"ttl\":60,\"expiresAt\":"
              + EXPIRES_AT
              + "}]}");
      Frame error = TestWebSocketClient.readFrame(socket.getInputStream());
      String errorText = new String(error.payload(), StandardCharsets.UTF_8);
      JsonObject parsed = JsonObject.parse(errorText);
      assertEquals("error", parsed.requireString("type"));
      assertNoPrivate(errorText, "agent foreign owner error");
    }
  }

  private static JsonObject readJson(Socket socket) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
    return JsonObject.parse(new String(frame.payload(), StandardCharsets.UTF_8));
  }

  private static Map<String, String> bearer(String token) {
    return Map.of("Authorization", "Bearer " + token);
  }

  private static final class Chain {
    final HttpServer.Handler handler;
    final SessionStore sessions = new SessionStore();

    Chain(RouterHandler router, SqliteRouteDao routes, String directoryToken) {
      FailedAuthThrottle failedAuth = permissiveThrottle();
      HttpServer.Handler browser =
          new BrowserAuth(router, path -> routes.findByPublicPath(path).map(Route::auth), sessions);
      HttpServer.Handler login =
          new LoginPage(browser, directoryToken::equals, sessions, failedAuth);
      this.handler = new TokenAuth(login, directoryToken::equals, failedAuth);
    }

    Response send(String method, String target, Map<String, String> headers) throws Exception {
      return handler.handle(new Request(method, target, headers, new byte[0]));
    }

    Response send(String method, String target, Map<String, String> headers, String body)
        throws Exception {
      return handler.handle(
          new Request(method, target, headers, body.getBytes(StandardCharsets.UTF_8)));
    }
  }

  private static FailedAuthThrottle permissiveThrottle() {
    return new FailedAuthThrottle(
        new TokenBucketRateLimiter(100, 1000.0, System::nanoTime),
        new TokenBucketRateLimiter(100, 1000.0, System::nanoTime));
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final GadgetToken ownerGadgetToken = GadgetToken.generate();
    final GadgetToken otherGadgetToken = GadgetToken.generate();
    final String ownerToken = ownerGadgetToken.token();
    final String otherToken = otherGadgetToken.token();
    final SqliteEndpointDao endpoints;
    final RouterHandler router;
    final Chain chain;

    Fixture(Path databaseFile) {
      database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
      gadgets.create(
          new Gadget("laptop-agent", Provider.NIXOS, Optional.of(ownerGadgetToken.tokenHash())));
      gadgets.create(
          new Gadget("phone-agent", Provider.TERMUX, Optional.of(otherGadgetToken.tokenHash())));
      SqliteRouteDao routes = new SqliteRouteDao(database);
      routes.create(route("herdr", "/herdr", AuthMode.GATEWAY_LOGIN));
      routes.create(route("localonly", "/localonly", AuthMode.PUBLIC));
      endpoints = new SqliteEndpointDao(database);
      endpoints.flip(endpoint("herdr", "laptop-agent", "https://herdr.example"));
      endpoints.flip(endpoint("localonly", "laptop-agent", "http://192.168.43.10:7681"));
      router =
          new RouterHandler(
              database,
              new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime),
              DIRECTORY_TOKEN::equals);
      chain = new Chain(router, routes, DIRECTORY_TOKEN);
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, router);
      server.start();
      return server;
    }
  }

  private static Endpoint endpoint(String service, String gadget, String address) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.of("http://10.0.0.5:7681"),
        List.of(
            new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.HOTSPOT, "192.168.43.10:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, "10.0.0.9:9999", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, EXPIRES_AT)));
  }

  private static Route route(String name, String publicPath, AuthMode authMode) {
    return new Route(
        name,
        Provider.NIXOS,
        Protocol.WEBSITE,
        publicPath,
        "http://127.0.0.1:7681",
        authMode,
        RouteStatus.ACTIVE,
        TunnelProvider.CLOUDFLARE_QUICK,
        ResolutionMode.REDIRECT,
        TunnelOwner.SUPERVISED,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "");
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden, String label) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError(label + " leaked <" + forbidden + "> in <" + actual + ">");
    }
  }

  private static void assertNoPrivate(String body, String label) {
    for (String privateValue : PRIVATE_VALUES) {
      assertNotContains(body, privateValue, label);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }
}
