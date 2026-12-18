package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.agent.GadgetLookup;
import dev.mbanucu.phonerouter.core.http.Request;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** JVM tests for the AuthProvider SPI, registry, per-surface strategy and built-in providers. */
public final class AuthProviderTest {
  private static final String DIRECTORY_TOKEN = "directory-secret";
  private static final String OWNER_TOKEN = "owner-token";
  private static final String OWNER_GADGET = "laptop-agent";

  public static void main(String[] args) throws Exception {
    registryListsBuiltInProvidersAndCapabilityTable();
    registryRejectsInvalidAndDuplicateProviders();
    selectionConfigDefaultsPerSurfaceAndRoundTripsJson();
    selectionConfigRejectsMissingAndInvalidEntries();
    selectorSelectsAndFallsBackPerSurface();
    selectorFailsClosedForUnavailableStubsAndThrowingProviders();
    bearerProviderPreservesSurfaceCredentials();
    directoryLoginProviderAuthenticatesOnlyValidSession();
    unavailableStubsRejectEveryCredential();
    recordsRejectInvalidInput();
    System.out.println("PASS AuthProviderTest");
  }

  private static void registryListsBuiltInProvidersAndCapabilityTable() {
    AuthProviderRegistry registry = registry();

    assertEquals(
        List.of(
            AuthProviderKind.BASIC,
            AuthProviderKind.BEARER,
            AuthProviderKind.DIRECTORY_LOGIN,
            AuthProviderKind.MTLS,
            AuthProviderKind.TAILSCALE_IDENTITY),
        registry.providers().stream().map(AuthProvider::kind).toList());
    assertEquals(
        Optional.of(registry.require(AuthProviderKind.BEARER)),
        registry.find(AuthProviderKind.BEARER));
    assertEquals(
        Optional.empty(), new AuthProviderRegistry().find(AuthProviderKind.BEARER));
    assertEquals(false, registry.require(AuthProviderKind.MTLS).capabilities().available());
    assertEquals(true, registry.require(AuthProviderKind.BEARER).capabilities().available());
    assertContains(
        assertThrows(
                IllegalArgumentException.class, () -> registry.require(null))
            .getMessage(),
        "provider kind");

    String expected =
        String.join(
            "\n",
            "| Provider | Available | Interactive | Description |",
            "| --- | --- | --- | --- |",
            "| basic | no | yes | HTTP basic auth is not implemented |",
            "| bearer | yes | no | Authorization bearer token for directory admin, agents"
                + " and events |",
            "| directory-login | yes | yes | browser login page issuing session cookies |",
            "| mtls | no | no | mTLS client certificates are not supported |",
            "| tailscale-identity | no | no | Tailscale identity headers are not supported |");
    assertEquals(expected, registry.capabilityTable());
  }

  private static void registryRejectsInvalidAndDuplicateProviders() {
    AuthProviderRegistry registry = new AuthProviderRegistry();
    registry.register(new BearerAuthProvider(DIRECTORY_TOKEN::equals, token -> Optional.empty()));

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                registry.register(
                    new BearerAuthProvider(DIRECTORY_TOKEN::equals, token -> Optional.empty())));
    assertContains(duplicate.getMessage(), "already registered");
    assertThrows(IllegalArgumentException.class, () -> registry.register(null));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeProvider((AuthProviderKind) null, true)));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeProvider(AuthProviderKind.BASIC, (AuthProviderCapabilities) null)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuthProviderRegistry().register(new FakeProvider(AuthProviderKind.BASIC, true)));
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.register(new FakeProvider(AuthProviderKind.BASIC, true)));
  }

  private static void selectionConfigDefaultsPerSurfaceAndRoundTripsJson() {
    AuthSelectionConfig defaults = AuthSelectionConfig.defaults();

    assertEquals(
        List.of(AuthProviderKind.BEARER),
        defaults.strategyFor(AuthSurface.ADMIN).providers());
    assertEquals(
        List.of(AuthProviderKind.DIRECTORY_LOGIN),
        defaults.strategyFor(AuthSurface.DIRECTORY).providers());
    assertEquals(
        List.of(AuthProviderKind.BEARER),
        defaults.strategyFor(AuthSurface.AGENT).providers());
    assertEquals(
        List.of(AuthProviderKind.BEARER),
        defaults.strategyFor(AuthSurface.EVENTS).providers());
    assertEquals(
        List.of(AuthProviderKind.BEARER, AuthProviderKind.DIRECTORY_LOGIN),
        defaults.strategyFor(AuthSurface.RESOLVE).providers());
    assertEquals(
        "{\"admin\":[\"bearer\"],\"directory\":[\"directory-login\"],"
            + "\"agent\":[\"bearer\"],\"events\":[\"bearer\"],"
            + "\"resolve\":[\"bearer\",\"directory-login\"]}",
        defaults.toJson());
    assertEquals(defaults, AuthSelectionConfig.fromJson(defaults.toJson()));

    AuthSelectionConfig configured =
        defaults.withStrategy(
            AuthSurface.ADMIN,
            new AuthStrategy(List.of(AuthProviderKind.MTLS, AuthProviderKind.BEARER)));
    assertEquals(
        List.of(AuthProviderKind.MTLS, AuthProviderKind.BEARER),
        configured.strategyFor(AuthSurface.ADMIN).providers());
    assertEquals(
        List.of(AuthProviderKind.BEARER),
        defaults.strategyFor(AuthSurface.ADMIN).providers());
    assertEquals(
        List.of(AuthProviderKind.MTLS, AuthProviderKind.BEARER),
        AuthStrategy.fromWireValues(List.of("mtls", "bearer")).providers());
  }

  private static void selectionConfigRejectsMissingAndInvalidEntries() {
    assertContains(
        assertThrows(IllegalArgumentException.class, () -> new AuthStrategy(null)).getMessage(),
        "providers");
    assertContains(
        assertThrows(IllegalArgumentException.class, () -> new AuthStrategy(List.of()))
            .getMessage(),
        "providers");
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuthStrategy(Arrays.asList(AuthProviderKind.BEARER, null)));
    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new AuthStrategy(
                    List.of(AuthProviderKind.BEARER, AuthProviderKind.BEARER)));
    assertContains(duplicate.getMessage(), "duplicate");
    assertThrows(IllegalArgumentException.class, () -> AuthStrategy.fromWireValues(null));
    assertThrows(IllegalArgumentException.class, () -> AuthProviderKind.fromWire(null));
    assertThrows(
        IllegalArgumentException.class, () -> AuthProviderKind.fromWire("kerberos"));
    assertThrows(IllegalArgumentException.class, () -> AuthSurface.fromWire(null));
    assertThrows(IllegalArgumentException.class, () -> AuthSurface.fromWire("unknown"));

    assertThrows(IllegalArgumentException.class, () -> new AuthSelectionConfig(null));
    Map<AuthSurface, AuthStrategy> partial = new EnumMap<>(AuthSurface.class);
    partial.put(AuthSurface.ADMIN, new AuthStrategy(List.of(AuthProviderKind.BEARER)));
    IllegalArgumentException missing =
        assertThrows(IllegalArgumentException.class, () -> new AuthSelectionConfig(partial));
    assertContains(missing.getMessage(), "missing auth surface");
    assertThrows(
        IllegalArgumentException.class,
        () -> AuthSelectionConfig.fromJson("{\"admin\":[\"bearer\"]}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> AuthSelectionConfig.fromJson("{\"admin\":[\"bogus\"]}"));
  }

  private static void selectorSelectsAndFallsBackPerSurface() {
    AuthProviderRegistry registry = registry();
    AuthProviderSelector selector = new AuthProviderSelector(registry);
    AuthSelectionConfig defaults = AuthSelectionConfig.defaults();

    AuthSelection admin =
        selector.select(
            defaults.strategyFor(AuthSurface.ADMIN),
            new AuthRequest(AuthSurface.ADMIN, request("GET", "/_admin/routes", Map.of())));
    assertEquals(Optional.of(AuthProviderKind.BEARER), admin.chosen().map(AuthProvider::kind));
    assertEquals("selected bearer", admin.reason());

    AuthSelection resolve =
        selector.select(
            defaults.strategyFor(AuthSurface.RESOLVE),
            new AuthRequest(AuthSurface.RESOLVE, request("GET", "/_resolve/herdr", Map.of())));
    assertEquals(
        List.of(AuthProviderKind.BEARER, AuthProviderKind.DIRECTORY_LOGIN),
        resolve.viableProviders().stream().map(AuthProvider::kind).toList());
    assertEquals("selected bearer", resolve.reason());

    AuthSelection fallback =
        selector.select(
            new AuthStrategy(List.of(AuthProviderKind.MTLS, AuthProviderKind.BEARER)),
            new AuthRequest(AuthSurface.ADMIN, request("GET", "/_admin/routes", Map.of())));
    assertEquals(Optional.of(AuthProviderKind.BEARER), fallback.chosen().map(AuthProvider::kind));
    assertEquals("selected bearer; skipped mtls (unavailable)", fallback.reason());

    AuthSelection limited =
        selector.select(
            defaults.strategyFor(AuthSurface.RESOLVE),
            new AuthRequest(AuthSurface.RESOLVE, request("GET", "/_resolve/herdr", Map.of())),
            Set.of(AuthProviderKind.DIRECTORY_LOGIN));
    assertEquals(
        Optional.of(AuthProviderKind.DIRECTORY_LOGIN),
        limited.chosen().map(AuthProvider::kind));
    assertEquals(
        "selected directory-login; skipped bearer (unavailable)", limited.reason());

    AuthSelection none =
        selector.select(
            new AuthStrategy(
                List.of(AuthProviderKind.MTLS, AuthProviderKind.TAILSCALE_IDENTITY)),
            new AuthRequest(AuthSurface.AGENT, request("GET", "/_agent", Map.of())));
    assertTrue(none.chosen().isEmpty(), "unavailable stubs must fail closed");
    assertEquals(
        "no viable provider; skipped mtls (unavailable), tailscale-identity (unavailable)",
        none.reason());

    AuthSelection missing =
        new AuthProviderSelector(new AuthProviderRegistry())
            .select(
                defaults.strategyFor(AuthSurface.ADMIN),
                new AuthRequest(AuthSurface.ADMIN, request("GET", "/_admin/routes", Map.of())));
    assertTrue(missing.chosen().isEmpty(), "empty registry must fail closed");
    assertEquals("no viable provider; skipped bearer (not registered)", missing.reason());

    assertThrows(IllegalArgumentException.class, () -> new AuthProviderSelector(null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            selector.select(
                null,
                new AuthRequest(AuthSurface.ADMIN, request("GET", "/_admin/routes", Map.of()))));
    assertThrows(
        IllegalArgumentException.class,
        () -> selector.select(defaults.strategyFor(AuthSurface.ADMIN), null));
  }

  private static void selectorFailsClosedForUnavailableStubsAndThrowingProviders() {
    AuthProviderRegistry registry = new AuthProviderRegistry();
    registry.register(new BearerAuthProvider(DIRECTORY_TOKEN::equals, token -> Optional.empty()));
    registry.register(
        new FakeProvider(AuthProviderKind.BASIC, true) {
          @Override
          public Optional<String> rejection(AuthRequest request) {
            throw new IllegalStateException("boom");
          }
        });
    registry.register(
        new FakeProvider(AuthProviderKind.MTLS, true) {
          @Override
          public Optional<AuthIdentity> authenticate(AuthRequest request) {
            throw new IllegalStateException("auth boom");
          }
        });
    AuthProviderSelector selector = new AuthProviderSelector(registry);

    AuthSelection skipped =
        selector.select(
            new AuthStrategy(List.of(AuthProviderKind.BASIC, AuthProviderKind.BEARER)),
            new AuthRequest(AuthSurface.ADMIN, request("GET", "/_admin/routes", Map.of())));
    assertEquals(Optional.of(AuthProviderKind.BEARER), skipped.chosen().map(AuthProvider::kind));
    assertEquals("selected bearer; skipped basic (rejection error: boom)", skipped.reason());

    AuthRequest bearer =
        new AuthRequest(
            AuthSurface.ADMIN,
            request(
                "GET",
                "/_admin/routes",
                Map.of("Authorization", "Bearer " + DIRECTORY_TOKEN)));
    assertEquals(
        Optional.of(AuthIdentity.directory()),
        selector.authenticate(
            new AuthStrategy(List.of(AuthProviderKind.MTLS, AuthProviderKind.BEARER)), bearer));
    assertEquals(
        Optional.empty(),
        selector.authenticate(new AuthStrategy(List.of(AuthProviderKind.MTLS)), bearer));
    assertEquals(
        Optional.empty(),
        selector.authenticate(new AuthStrategy(List.of(AuthProviderKind.BASIC)), bearer));
    assertThrows(
        IllegalArgumentException.class,
        () -> selector.authenticate(null, bearer));
    assertThrows(
        IllegalArgumentException.class,
        () -> selector.authenticate(new AuthStrategy(List.of(AuthProviderKind.BEARER)), null));
  }

  private static void bearerProviderPreservesSurfaceCredentials() {
    AuthProvider bearer = registry().require(AuthProviderKind.BEARER);

    assertEquals(
        Optional.of(AuthIdentity.directory()),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.ADMIN,
                request(
                    "GET",
                    "/_admin/routes",
                    Map.of("Authorization", "Bearer " + DIRECTORY_TOKEN)))));
    assertEquals(
        Optional.empty(),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.ADMIN,
                request(
                    "GET",
                    "/_admin/routes",
                    Map.of("Authorization", "Bearer " + OWNER_TOKEN)))));
    assertEquals(
        Optional.empty(),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.ADMIN,
                request("GET", "/_admin/routes", Map.of("Authorization", "Bearer wrong")))));
    assertEquals(
        Optional.empty(),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.ADMIN,
                request("GET", "/_admin/routes", Map.of("Authorization", "Basic abc")))));

    assertEquals(
        Optional.of(AuthIdentity.gadget(OWNER_GADGET)),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.AGENT,
                request(
                    "GET",
                    "/_agent",
                    Map.of("Authorization", "Bearer " + OWNER_TOKEN)))));
    assertEquals(
        Optional.empty(),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.EVENTS,
                request(
                    "GET",
                    "/_events",
                    Map.of("Authorization", "Bearer " + DIRECTORY_TOKEN)))));
    assertEquals(
        Optional.of(AuthIdentity.gadget(OWNER_GADGET)),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.RESOLVE,
                request(
                    "GET",
                    "/_resolve/herdr",
                    Map.of("Authorization", "Bearer " + OWNER_TOKEN)))));
    assertEquals(
        Optional.of(AuthIdentity.directory()),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.RESOLVE,
                request(
                    "GET",
                    "/_resolve/herdr",
                    Map.of("Authorization", "Bearer " + DIRECTORY_TOKEN)))));
    assertEquals(
        Optional.empty(),
        bearer.authenticate(
            new AuthRequest(
                AuthSurface.DIRECTORY,
                request(
                    "GET",
                    "/secret",
                    Map.of("Authorization", "Bearer " + DIRECTORY_TOKEN)))));
    assertEquals(
        Optional.empty(),
        bearer.authenticate(
            new AuthRequest(AuthSurface.ADMIN, request("GET", "/_admin/routes", Map.of()))));
    assertThrows(
        IllegalArgumentException.class, () -> new BearerAuthProvider(null, token -> Optional.empty()));
    assertThrows(IllegalArgumentException.class, () -> new BearerAuthProvider(token -> true, null));
  }

  private static void directoryLoginProviderAuthenticatesOnlyValidSession() {
    SessionStore sessions = new SessionStore();
    AuthProvider login =
        new DirectoryLoginAuthProvider(sessions);
    String session = sessions.create();

    assertEquals(
        Optional.of(AuthIdentity.session()),
        login.authenticate(
            new AuthRequest(
                AuthSurface.DIRECTORY,
                request(
                    "GET",
                    "/secret",
                    Map.of("Cookie", SessionCookie.NAME + "=" + session)))));
    assertEquals(
        Optional.of(AuthIdentity.session()),
        login.authenticate(
            new AuthRequest(
                AuthSurface.RESOLVE,
                request(
                    "GET",
                    "/_resolve/herdr",
                    Map.of("Cookie", SessionCookie.NAME + "=" + session)))));
    assertEquals(
        Optional.empty(),
        login.authenticate(
            new AuthRequest(
                AuthSurface.DIRECTORY,
                request(
                    "GET",
                    "/secret",
                    Map.of("Cookie", SessionCookie.NAME + "=missing")))));
    assertEquals(
        Optional.empty(),
        login.authenticate(
            new AuthRequest(AuthSurface.DIRECTORY, request("GET", "/secret", Map.of()))));
    assertThrows(IllegalArgumentException.class, () -> new DirectoryLoginAuthProvider(null));
  }

  private static void unavailableStubsRejectEveryCredential() {
    List<AuthProvider> stubs =
        List.of(
            new MtlsAuthProvider(),
            new TailscaleIdentityAuthProvider(),
            new BasicAuthProvider());
    List<AuthRequest> attempts =
        List.of(
            new AuthRequest(
                AuthSurface.ADMIN,
                request(
                    "GET",
                    "/_admin/routes",
                    Map.of(
                        "X-SSL-Client-Verify", "SUCCESS",
                        "X-Forwarded-Client-Cert", "URI=spiffe://phone/laptop",
                        "Tailscale-User-Login", "michael@example",
                        "Authorization", "Basic dXNlcjpwYXNz"))),
            new AuthRequest(
                AuthSurface.AGENT,
                request(
                    "GET",
                    "/_agent",
                    Map.of(
                        "X-SSL-Client-Verify", "SUCCESS",
                        "Tailscale-User-Login", "michael@example",
                        "Authorization", "Basic dXNlcjpwYXNz"))));

    for (AuthProvider stub : stubs) {
      assertEquals(false, stub.capabilities().available());
      for (AuthRequest attempt : attempts) {
        assertEquals(Optional.empty(), stub.authenticate(attempt));
        assertEquals(Optional.of("unavailable"), stub.rejection(attempt));
      }
    }
    assertEquals(false, new MtlsAuthProvider().capabilities().interactive());
    assertEquals(false, new TailscaleIdentityAuthProvider().capabilities().interactive());
    assertEquals(true, new BasicAuthProvider().capabilities().interactive());

    AuthProviderSelector selector = new AuthProviderSelector(registry());
    for (AuthProvider stub : stubs) {
      AuthRequest attempt = attempts.get(0);
      AuthSelection selection =
          selector.select(new AuthStrategy(List.of(stub.kind())), attempt);
      assertTrue(selection.chosen().isEmpty(), stub.kind().wireValue() + " must fail closed");
      assertEquals(
          Optional.empty(),
          selector.authenticate(new AuthStrategy(List.of(stub.kind())), attempt));
    }
  }

  private static void recordsRejectInvalidInput() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuthProviderCapabilities(false, false, " "));
    assertThrows(
        IllegalArgumentException.class, () -> new AuthRequest(null, request("GET", "/", Map.of())));
    assertThrows(IllegalArgumentException.class, () -> new AuthRequest(AuthSurface.ADMIN, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuthIdentity(null, "subject"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuthIdentity(AuthProviderKind.BEARER, " "));
    assertThrows(IllegalArgumentException.class, () -> new AuthSelection(List.of(), " "));
    assertThrows(IllegalArgumentException.class, () -> new AuthSelection(null, "reason"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuthSelection(java.util.Arrays.asList((AuthProvider) null), "reason"));
  }

  private static AuthProviderRegistry registry() {
    GadgetLookup lookup =
        token -> OWNER_TOKEN.equals(token) ? Optional.of(OWNER_GADGET) : Optional.empty();
    return BuiltInAuthProviders.registry(DIRECTORY_TOKEN::equals, lookup, new SessionStore());
  }

  private static Request request(String method, String target, Map<String, String> headers) {
    return new Request(method, target, headers, new byte[0]);
  }

  private static class FakeProvider implements AuthProvider {
    private final AuthProviderKind kind;
    private final AuthProviderCapabilities capabilities;

    FakeProvider(AuthProviderKind kind, boolean available) {
      this(kind, new AuthProviderCapabilities(available, false, "fake provider"));
    }

    FakeProvider(AuthProviderKind kind, AuthProviderCapabilities capabilities) {
      this.kind = kind;
      this.capabilities = capabilities;
    }

    @Override
    public AuthProviderKind kind() {
      return kind;
    }

    @Override
    public AuthProviderCapabilities capabilities() {
      return capabilities;
    }

    @Override
    public Optional<AuthIdentity> authenticate(AuthRequest request) {
      return Optional.empty();
    }
  }

  private static void assertContains(String text, String fragment) {
    if (text == null || !text.contains(fragment)) {
      throw new AssertionError("expected <" + text + "> to contain <" + fragment + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static IllegalArgumentException assertThrows(
      Class<IllegalArgumentException> type, Runnable action) {
    try {
      action.run();
    } catch (IllegalArgumentException error) {
      return error;
    }
    throw new AssertionError("expected " + type.getSimpleName());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
