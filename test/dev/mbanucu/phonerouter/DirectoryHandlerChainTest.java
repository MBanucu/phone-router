package dev.mbanucu.phonerouter;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.BrowserAuth;
import dev.mbanucu.phonerouter.core.auth.LoginPage;
import dev.mbanucu.phonerouter.core.auth.SessionCookie;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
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
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Wiring test: the shared session store opens the full private redirect view after login. */
public final class DirectoryHandlerChainTest {
  private static final long NOW = 4_000_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;
  private static final String DIRECTORY_TOKEN = "directory-secret";
  private static final String PRIVATE_ENDPOINT = "http://192.168.43.10:7681";
  private static final List<String> PRIVATE_VALUES =
      List.of("192.168.43.10:7681", "127.0.0.1:7681", "10.0.0.5:7681");

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-directory-chain-test");
    try {
      sharedSessionAuthorizesPrivateRedirect(directory.resolve("chain.db"));
    } finally {
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(path);
        }
      }
    }
    System.out.println("PASS DirectoryHandlerChainTest");
  }

  private static void sharedSessionAuthorizesPrivateRedirect(Path databaseFile) throws Exception {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    SqliteRouteDao routes = new SqliteRouteDao(database);
    routes.create(route());
    new SqliteEndpointDao(database).flip(endpoint());
    SessionStore sessions = new SessionStore();
    RouterHandler router =
        new RouterHandler(
            database, DIRECTORY_TOKEN::equals, new TunnelProviderRegistry(), sessions);
    FailedAuthThrottle failedAuth = new FailedAuthThrottle();
    HttpServer.Handler browser =
        new BrowserAuth(router, path -> routes.findByPublicPath(path).map(Route::auth), sessions);
    HttpServer.Handler login =
        new LoginPage(browser, DIRECTORY_TOKEN::equals, sessions, failedAuth);
    HttpServer.Handler chain = new TokenAuth(login, DIRECTORY_TOKEN::equals, failedAuth);

    Response anon = chain.handle(new Request("GET", "/secret", Map.of(), new byte[0]));
    assertEquals(404, anon.status());
    assertNoPrivate(bodyText(anon), "anonymous redirect");

    Response loginResponse =
        chain.handle(
            new Request(
                "POST",
                "/_login",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                ("token=" + DIRECTORY_TOKEN + "&next=%2Fsecret").getBytes(StandardCharsets.UTF_8)));
    assertEquals(303, loginResponse.status());
    String setCookie = loginResponse.headers().get("Set-Cookie");
    String session = sessionValue(setCookie);

    Response authorized =
        chain.handle(
            new Request(
                "GET",
                "/secret",
                Map.of("Cookie", SessionCookie.NAME + "=" + session),
                new byte[0]));
    assertEquals(302, authorized.status());
    assertEquals(PRIVATE_ENDPOINT, authorized.headers().get("Location"));
  }

  private static String sessionValue(String setCookie) {
    if (setCookie == null) {
      throw new AssertionError("login did not set a session cookie");
    }
    int start = setCookie.indexOf('=') + 1;
    int end = setCookie.indexOf(';');
    return end < 0 ? setCookie.substring(start) : setCookie.substring(start, end);
  }

  private static Route route() {
    return new Route(
        "secret",
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/secret",
        "http://127.0.0.1:7681",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.CLOUDFLARE_QUICK,
        ResolutionMode.REDIRECT,
        TunnelOwner.SUPERVISED,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "");
  }

  private static Endpoint endpoint() {
    return new Endpoint(
        "secret",
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        PRIVATE_ENDPOINT,
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.of("http://10.0.0.5:7681"),
        List.of(new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, EXPIRES_AT)));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void assertNoPrivate(String body, String label) {
    for (String privateValue : PRIVATE_VALUES) {
      if (body.contains(privateValue)) {
        throw new AssertionError(label + " leaked <" + privateValue + "> in <" + body + ">");
      }
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
