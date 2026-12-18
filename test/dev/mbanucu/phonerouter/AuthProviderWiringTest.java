package dev.mbanucu.phonerouter;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.agent.TokenGadgetLookup;
import dev.mbanucu.phonerouter.core.auth.AuthProvider;
import dev.mbanucu.phonerouter.core.auth.AuthProviderKind;
import dev.mbanucu.phonerouter.core.auth.AuthProviderRegistry;
import dev.mbanucu.phonerouter.core.auth.AuthSelectionConfig;
import dev.mbanucu.phonerouter.core.auth.AuthStrategy;
import dev.mbanucu.phonerouter.core.auth.AuthSurface;
import dev.mbanucu.phonerouter.core.auth.BasicAuthProvider;
import dev.mbanucu.phonerouter.core.auth.BrowserAuth;
import dev.mbanucu.phonerouter.core.auth.BuiltInAuthProviders;
import dev.mbanucu.phonerouter.core.auth.LoginPage;
import dev.mbanucu.phonerouter.core.auth.MtlsAuthProvider;
import dev.mbanucu.phonerouter.core.auth.SessionCookie;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.auth.TailscaleIdentityAuthProvider;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.controlplane.BuiltInControlPlaneTransports;
import dev.mbanucu.phonerouter.core.events.BuiltInEventTransports;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Wiring test: RouterService installs the built-in AuthProvider registry and per-surface policy.
 */
public final class AuthProviderWiringTest {
  private static final String DIRECTORY_TOKEN = "directory-secret";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-auth-provider-wiring-test");
    try {
      routerServiceWiresBuiltInAuthProviders();
      routerHandlerExposesBuiltInsAndSurfaceSelection(directory.resolve("wiring.db"));
      defaultMiddlewareAuthenticatesUnchanged(directory.resolve("middleware.db"));
      unavailableStubSelectionRejectsCredentials(directory.resolve("stubs.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AuthProviderWiringTest");
  }

  private static void routerServiceWiresBuiltInAuthProviders() throws IOException {
    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));
    assertContains(service, "BuiltInAuthProviders.registry");
    assertContains(service, "AuthSelectionConfig.defaults");
    assertContains(service, "authProviders");
    assertContains(service, "authConfig");
    assertContains(service, "new BrowserAuth(");
    assertContains(service, "new TokenAuth(");
    assertContains(service, "new RouterHandler(");
  }

  private static void routerHandlerExposesBuiltInsAndSurfaceSelection(Path databaseFile) {
    SqliteCliDatabase database = database(databaseFile);
    SessionStore sessions = new SessionStore();
    AuthProviderRegistry providers =
        BuiltInAuthProviders.registry(
            DIRECTORY_TOKEN::equals, new TokenGadgetLookup(database), sessions);
    AuthSelectionConfig config = AuthSelectionConfig.defaults();
    RouterHandler router =
        new RouterHandler(
            database,
            DIRECTORY_TOKEN::equals,
            new TunnelProviderRegistry(),
            sessions,
            BuiltInEventTransports.registry(),
            BuiltInControlPlaneTransports.registry(),
            providers,
            config);

    assertEquals(
        List.of(
            AuthProviderKind.BASIC,
            AuthProviderKind.BEARER,
            AuthProviderKind.DIRECTORY_LOGIN,
            AuthProviderKind.MTLS,
            AuthProviderKind.TAILSCALE_IDENTITY),
        router.authProviders().providers().stream().map(AuthProvider::kind).toList());
    assertEquals(config, router.authSelectionConfig());
    assertEquals(
        List.of(AuthProviderKind.BEARER),
        router.authSelectionConfig().strategyFor(AuthSurface.ADMIN).providers());
    assertEquals(
        List.of(AuthProviderKind.DIRECTORY_LOGIN),
        router.authSelectionConfig().strategyFor(AuthSurface.DIRECTORY).providers());
    assertEquals(
        List.of(AuthProviderKind.BEARER),
        router.authSelectionConfig().strategyFor(AuthSurface.AGENT).providers());
    assertEquals(
        List.of(AuthProviderKind.BEARER),
        router.authSelectionConfig().strategyFor(AuthSurface.EVENTS).providers());
    assertEquals(
        List.of(AuthProviderKind.BEARER, AuthProviderKind.DIRECTORY_LOGIN),
        router.authSelectionConfig().strategyFor(AuthSurface.RESOLVE).providers());
    assertTrue(
        router.authProviders().capabilityTable().contains("| bearer | yes | no |"),
        "wired registry renders built-in auth capabilities");
  }

  private static void defaultMiddlewareAuthenticatesUnchanged(Path databaseFile) throws Exception {
    SqliteCliDatabase database = database(databaseFile);
    SessionStore sessions = new SessionStore();
    AuthProviderRegistry providers =
        BuiltInAuthProviders.registry(
            DIRECTORY_TOKEN::equals, new TokenGadgetLookup(database), sessions);
    AuthSelectionConfig config = AuthSelectionConfig.defaults();
    HttpServer.Handler ok =
        request -> Response.text(200, "text/plain; charset=utf-8", "handled " + request.path());
    FailedAuthThrottle failedAuth = new FailedAuthThrottle();
    HttpServer.Handler browser =
        new BrowserAuth(ok, path -> Optional.of(AuthMode.GATEWAY_LOGIN), providers, config);
    HttpServer.Handler login =
        new LoginPage(browser, DIRECTORY_TOKEN::equals, sessions, failedAuth);
    HttpServer.Handler admin = new TokenAuth(login, failedAuth, providers, config);

    Response anonymous = admin.handle(request("GET", "/_admin/routes", Map.of()));
    assertEquals(401, anonymous.status());
    assertEquals("Bearer", anonymous.headers().get("WWW-Authenticate"));

    Response bearer =
        admin.handle(
            request("GET", "/_admin/routes", Map.of("Authorization", "Bearer " + DIRECTORY_TOKEN)));
    assertEquals(200, bearer.status());
    assertEquals("handled /_admin/routes", bodyText(bearer));

    Response deniedBrowser = admin.handle(request("GET", "/secret", Map.of()));
    assertEquals(404, deniedBrowser.status());

    Response loginResponse =
        admin.handle(
            new Request(
                "POST",
                "/_login",
                Map.of("Content-Type", "application/x-www-form-urlencoded"),
                ("token=" + DIRECTORY_TOKEN + "&next=%2Fsecret").getBytes(StandardCharsets.UTF_8)));
    assertEquals(303, loginResponse.status());
    String session = sessionValue(loginResponse.headers().get("Set-Cookie"));
    Response browserResponse =
        admin.handle(
            request("GET", "/secret", Map.of("Cookie", SessionCookie.NAME + "=" + session)));
    assertEquals(200, browserResponse.status());
    assertEquals("handled /secret", bodyText(browserResponse));
  }

  private static void unavailableStubSelectionRejectsCredentials(Path databaseFile)
      throws Exception {
    SqliteCliDatabase database = database(databaseFile);
    SessionStore sessions = new SessionStore();
    AuthProviderRegistry providers =
        BuiltInAuthProviders.registry(
            DIRECTORY_TOKEN::equals, new TokenGadgetLookup(database), sessions);
    AuthSelectionConfig lockedDown =
        AuthSelectionConfig.defaults()
            .withStrategy(AuthSurface.ADMIN, new AuthStrategy(List.of(AuthProviderKind.MTLS)))
            .withStrategy(
                AuthSurface.DIRECTORY,
                new AuthStrategy(
                    List.of(AuthProviderKind.TAILSCALE_IDENTITY, AuthProviderKind.BASIC)))
            .withStrategy(AuthSurface.AGENT, new AuthStrategy(List.of(AuthProviderKind.MTLS)))
            .withStrategy(
                AuthSurface.EVENTS,
                new AuthStrategy(
                    List.of(AuthProviderKind.TAILSCALE_IDENTITY, AuthProviderKind.BASIC)));
    AtomicBoolean reached = new AtomicBoolean();
    HttpServer.Handler ok =
        request -> {
          reached.set(true);
          return Response.text(200, "text/plain; charset=utf-8", "must not be reached");
        };
    FailedAuthThrottle failedAuth = new FailedAuthThrottle();
    HttpServer.Handler admin = new TokenAuth(ok, failedAuth, providers, lockedDown);

    Response bearer =
        admin.handle(
            request(
                "GET",
                "/_admin/routes",
                Map.of(
                    "Authorization",
                    "Bearer " + DIRECTORY_TOKEN,
                    "X-SSL-Client-Verify",
                    "SUCCESS")));
    assertEquals(401, bearer.status());
    assertTrue(!reached.get(), "unavailable admin provider must reject before delegate");

    String session = sessions.create();
    HttpServer.Handler browser =
        new BrowserAuth(ok, path -> Optional.of(AuthMode.GATEWAY_LOGIN), providers, lockedDown);
    Response sessionResponse =
        browser.handle(
            request(
                "GET",
                "/secret",
                Map.of(
                    "Cookie", SessionCookie.NAME + "=" + session,
                    "Tailscale-User-Login", "michael@example",
                    "Authorization", "Basic dXNlcjpwYXNz")));
    assertEquals(404, sessionResponse.status());
    assertTrue(!reached.get(), "unavailable directory providers must reject before delegate");
    RouterHandler router =
        new RouterHandler(
            database,
            DIRECTORY_TOKEN::equals,
            new TunnelProviderRegistry(),
            sessions,
            BuiltInEventTransports.registry(),
            BuiltInControlPlaneTransports.registry(),
            providers,
            lockedDown);
    Map<String, String> bearerHeaders = Map.of("Authorization", "Bearer " + DIRECTORY_TOKEN);
    assertEquals(401, router.handle(request("GET", "/_agent", bearerHeaders)).status());
    assertEquals(401, router.handle(request("GET", "/_events", bearerHeaders)).status());
    assertEquals(
        401, router.handle(request("GET", "/_events/sse?ticket=x", bearerHeaders)).status());
    assertTrue(new MtlsAuthProvider().capabilities().available() == false, "mtls stub");
    assertTrue(
        new TailscaleIdentityAuthProvider().capabilities().available() == false, "tailscale stub");
    assertTrue(new BasicAuthProvider().capabilities().available() == false, "basic stub");
  }

  private static SqliteCliDatabase database(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return database;
  }

  private static Request request(String method, String target, Map<String, String> headers) {
    return new Request(method, target, headers, new byte[0]);
  }

  private static String sessionValue(String setCookie) {
    if (setCookie == null) {
      throw new AssertionError("login did not set a session cookie");
    }
    int start = setCookie.indexOf('=') + 1;
    int end = setCookie.indexOf(';');
    return end < 0 ? setCookie.substring(start) : setCookie.substring(start, end);
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
