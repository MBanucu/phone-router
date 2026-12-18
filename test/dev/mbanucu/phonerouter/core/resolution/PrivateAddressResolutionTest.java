package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Leak-matrix tests for /_resolve and browser redirects across caller identities. */
public final class PrivateAddressResolutionTest {
  private static final long NOW = 4_000_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;
  private static final String DIRECTORY_TOKEN = "directory-secret";
  private static final String PUBLIC_TUNNEL = "https://tunnel.example";
  private static final String PUBLIC_PROXY = "https://proxy.example";
  private static final String PRIVATE_ENDPOINT = "http://192.168.43.10:7681";
  private static final List<String> PRIVATE_VALUES =
      List.of(
          "127.0.0.1:7681",
          "192.168.43.10:7681",
          "172.16.0.2:7681",
          "100.64.0.5:7681",
          "10.0.0.5:7681",
          "10.0.0.9:9999",
          "phone.local:8080");

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-private-resolution-test");
    try {
      resolveLeakMatrixPerCaller(directory.resolve("resolve.db"));
      resolvePrivateEndpointFailsClosed(directory.resolve("resolve-private-endpoint.db"));
      redirectLeakMatrixPerCaller(directory.resolve("redirect.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS PrivateAddressResolutionTest");
  }

  private static void resolveLeakMatrixPerCaller(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);

    assertResolvedWithoutPrivate(fixture, "anon", Collections.emptyMap());
    assertResolvedWithoutPrivate(
        fixture, "gadget-other", bearer(fixture.otherGadgetToken.token()));

    String ownerBody = resolveBody(fixture, bearer(fixture.ownerToken));
    assertContains(ownerBody, PUBLIC_TUNNEL);
    assertContains(ownerBody, PUBLIC_PROXY);
    for (String privateValue : PRIVATE_VALUES) {
      assertContains(ownerBody, privateValue);
    }
    assertContains(ownerBody, "\"fallback\"");

    String directoryBody = resolveBody(fixture, bearer(DIRECTORY_TOKEN));
    assertContains(directoryBody, PUBLIC_TUNNEL);
    for (String privateValue : PRIVATE_VALUES) {
      assertContains(directoryBody, privateValue);
    }
    assertContains(directoryBody, "\"fallback\"");
  }

  private static void resolvePrivateEndpointFailsClosed(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    fixture.endpoints.flip(privateEndpoint("localonly", fixture.otherGadget));

    assertNotFoundWithoutPrivate(fixture, "anon", "/_resolve/localonly", Collections.emptyMap());
    assertNotFoundWithoutPrivate(
        fixture,
        "gadget-other",
        "/_resolve/localonly",
        bearer(fixture.ownerToken));
    assertNotFoundWithoutPrivate(
        fixture,
        "directory",
        "/_resolve/localonly",
        bearer(DIRECTORY_TOKEN));
    // The owning gadget and the directory token are authorized to see the full view.
    String ownerBody = resolveBody(fixture, fixture.otherGadgetToken.token(), "localonly");
    assertContains(ownerBody, PRIVATE_ENDPOINT);
    String directoryBody = resolveBody(fixture, bearer(DIRECTORY_TOKEN), "localonly");
    assertContains(directoryBody, PRIVATE_ENDPOINT);
  }

  private static void redirectLeakMatrixPerCaller(Path databaseFile) throws Exception {
    Fixture fixture = fixture(databaseFile);
    fixture.endpoints.flip(privateEndpoint("localonly", fixture.otherGadget));

    Response anon = fixture.send("GET", "/localonly", Collections.emptyMap());
    assertNotFoundWithoutPrivate(anon);

    Response other =
        fixture.send("GET", "/localonly", bearer(fixture.ownerGadgetToken.token()));
    assertNotFoundWithoutPrivate(other);

    Response owner =
        fixture.send("GET", "/localonly", bearer(fixture.otherGadgetToken.token()));
    assertEquals(302, owner.status());
    assertEquals(PRIVATE_ENDPOINT, owner.headers().get("Location"));

    Response directory = fixture.send("GET", "/localonly", bearer(DIRECTORY_TOKEN));
    assertEquals(302, directory.status());
    assertEquals(PRIVATE_ENDPOINT, directory.headers().get("Location"));

    Response publicTarget = fixture.send("GET", "/herdr", Collections.emptyMap());
    assertEquals(302, publicTarget.status());
    assertEquals("https://herdr.example", publicTarget.headers().get("Location"));
  }

  private static void assertResolvedWithoutPrivate(
      Fixture fixture, String caller, Map<String, String> headers) throws Exception {
    Response response = fixture.send("GET", "/_resolve/herdr", headers);
    assertEquals(200, response.status());
    String body = bodyText(response);
    assertContains(body, PUBLIC_TUNNEL);
    assertContains(body, PUBLIC_PROXY);
    for (String privateValue : PRIVATE_VALUES) {
      assertNotContains(body, privateValue, caller + " resolve");
    }
    assertNotContains(body, "\"fallback\"", caller + " private fallback");
  }

  private static String resolveBody(Fixture fixture, Map<String, String> headers)
      throws Exception {
    return resolveBody(fixture, headers, "herdr");
  }

  private static String resolveBody(Fixture fixture, Map<String, String> headers, String service)
      throws Exception {
    Response response = fixture.send("GET", "/_resolve/" + service, headers);
    assertEquals(200, response.status());
    return bodyText(response);
  }

  private static String resolveBody(Fixture fixture, String token, String service)
      throws Exception {
    return resolveBody(fixture, bearer(token), service);
  }

  private static String resolveBody(Fixture fixture, String token) throws Exception {
    return resolveBody(fixture, bearer(token), "herdr");
  }

  private static void assertNotFoundWithoutPrivate(
      Fixture fixture, String caller, String target, Map<String, String> headers)
      throws Exception {
    assertNotFoundWithoutPrivate(fixture.send("GET", target, headers), caller);
  }

  private static void assertNotFoundWithoutPrivate(Response response) {
    assertNotFoundWithoutPrivate(response, "caller");
  }

  private static void assertNotFoundWithoutPrivate(Response response, String caller) {
    assertEquals(404, response.status());
    String body = bodyText(response);
    for (String privateValue : PRIVATE_VALUES) {
      assertNotContains(body, privateValue, caller);
    }
    assertNotContains(String.valueOf(response.headers().get("Location")), PRIVATE_ENDPOINT, caller);
  }

  private static Map<String, String> bearer(String token) {
    return Map.of("Authorization", "Bearer " + token);
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    Fixture fixture = new Fixture(database);
    SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
    gadgets.create(
        new Gadget("laptop-agent", Provider.NIXOS, Optional.of(fixture.ownerGadgetToken.tokenHash())));
    gadgets.create(
        new Gadget("phone-agent", Provider.TERMUX, Optional.of(fixture.otherGadgetToken.tokenHash())));
    SqliteRouteDao routes = new SqliteRouteDao(database);
    routes.create(route("herdr", "/herdr", AuthMode.GATEWAY_LOGIN));
    routes.create(route("localonly", "/localonly", AuthMode.PUBLIC));
    fixture.endpoints.flip(publicEndpointWithPrivatePaths("herdr", "laptop-agent"));
    return fixture;
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final GadgetToken ownerGadgetToken = GadgetToken.generate();
    final GadgetToken otherGadgetToken = GadgetToken.generate();
    final String ownerToken = ownerGadgetToken.token();
    final String otherGadget = "phone-agent";
    final String ownerGadget = "laptop-agent";
    final SqliteEndpointDao endpoints;
    final RouterHandler handler;

    Fixture(SqliteCliDatabase database) {
      this.database = database;
      this.endpoints = new SqliteEndpointDao(database);
      Set<String> accepted =
          Set.of(DIRECTORY_TOKEN, ownerGadgetToken.token(), otherGadgetToken.token());
      TokenVerifier verifier = accepted::contains;
      this.handler = new RouterHandler(database, verifier);
    }

    Response send(String method, String target, Map<String, String> headers) throws Exception {
      return handler.handle(new Request(method, target, headers, new byte[0]));
    }
  }

  private static Endpoint publicEndpointWithPrivatePaths(String service, String gadget) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.of("http://10.0.0.5:7681"),
        List.of(
            new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.HOTSPOT, "192.168.43.10:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.USB, "172.16.0.2:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.OVERLAY, "100.64.0.5:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, "10.0.0.9:9999", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, "phone.local:8080", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, PUBLIC_TUNNEL, 60, EXPIRES_AT),
            new Candidate(CandidateKind.PROXY_FALLBACK, PUBLIC_PROXY, 60, EXPIRES_AT)));
  }

  private static Endpoint privateEndpoint(String service, String gadget) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        PRIVATE_ENDPOINT,
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of(new Candidate(CandidateKind.HOTSPOT, "192.168.43.10:7681", 60, EXPIRES_AT)));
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
      throw new AssertionError(label + " leaked private value <" + forbidden + "> in <" + actual + ">");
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
