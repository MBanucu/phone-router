package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** JVM tests for ngrok MCP OAuth discovery, PKCE authorization, callback, refresh and revoke. */
public final class NgrokOAuthTest {
  private static final String RESOURCE = "https://mcp.ngrok.com/mcp";
  private static final String CLIENT_ID =
      "https://cdn.jsdelivr.net/gh/MBanucu/phone-router@main/config/ngrok-oauth-client.json";
  private static final String METADATA_URL =
      "https://mcp.ngrok.com/.well-known/oauth-protected-resource/mcp";
  private static final String ISSUER = "https://login.ngrok.com";
  private static final String AUTHORIZATION_ENDPOINT = ISSUER + "/authorize";
  private static final String TOKEN_ENDPOINT = ISSUER + "/token";
  private static final String REVOCATION_ENDPOINT = ISSUER + "/revoke";
  private static final String ACCESS_TOKEN = "fake_access_token_for_tests_only_1234567890";
  private static final String REFRESH_TOKEN = "fake_refresh_token_for_tests_only_1234567890";
  private static final String NEW_ACCESS_TOKEN = "fake_new_access_token_for_tests_only_1234567890";
  private static final String NEW_REFRESH_TOKEN =
      "fake_new_refresh_token_for_tests_only_1234567890";
  private static final long NOW = 1_800_000_000_000L;

  public static void main(String[] args) throws Exception {
    discoversProtectedResourceFromChallengeAndBuildsPkceAuthorization();
    fallsBackToWellKnownMetadataAndOpenIdDiscovery();
    rejectsInvalidDiscoveryAndMissingPkceSupport();
    completesAuthorizationWithValidatedStateAndPkceVerifier();
    rejectsCallbackStateErrorsDuplicatesAndOAuthErrors();
    refreshesTokensAndRotatesRefreshToken();
    rejectsMalformedTokenResponsesWithoutLeakingSecrets();
    revokesTokensWhenEndpointIsAdvertised();
    callbackServerAcceptsLoopbackCallbackAndRejectsWrongPath();
    callbackServerTimesOutBoundedly();
    flowStoresTokensAndFencesConcurrentCredentialChanges();
    flowFallsBackToFreeLoopbackPortWhenPreferredPortIsOccupied();
    System.out.println("PASS NgrokOAuthTest");
  }

  private static void discoversProtectedResourceFromChallengeAndBuildsPkceAuthorization()
      throws Exception {
    FakeOAuthTransport transport = new FakeOAuthTransport();
    transport.gets.put(
        RESOURCE,
        new NgrokOAuthTransport.Response(
            401,
            "text/plain",
            "Unauthorized",
            Map.of(
                "WWW-Authenticate",
                "Bearer resource_metadata=\"" + METADATA_URL + "\", scope=\"ngrok:usage:read\"")));
    transport.gets.put(METADATA_URL, resourceMetadata());
    transport.gets.put(
        ISSUER + "/.well-known/oauth-authorization-server", authorizationServerMetadata(true));
    NgrokOAuthClient client = client(transport, "http://127.0.0.1:18787/oauth/callback");

    NgrokOAuthClient.PendingAuthorization pending = client.beginAuthorization();

    URI authorization = pending.authorizationUri();
    assertEquals(
        AUTHORIZATION_ENDPOINT,
        authorization.getScheme() + "://" + authorization.getAuthority() + authorization.getPath());
    Map<String, String> query = parseQuery(authorization.getRawQuery());
    assertEquals("code", query.get("response_type"));
    assertEquals(CLIENT_ID, query.get("client_id"));
    assertEquals("http://127.0.0.1:18787/oauth/callback", query.get("redirect_uri"));
    assertEquals("ngrok:usage:read ngrok:limits:read", query.get("scope"));
    assertEquals(RESOURCE, query.get("resource"));
    assertEquals("S256", query.get("code_challenge_method"));
    assertEquals(pending.state(), query.get("state"));
    assertEquals(43, pending.codeVerifier().length());
    assertEquals(pkceChallenge(pending.codeVerifier()), query.get("code_challenge"));
    assertEquals(
        List.of(RESOURCE, METADATA_URL, ISSUER + "/.well-known/oauth-authorization-server"),
        transport.getRequests);
    assertNotContains(pending.toString(), pending.codeVerifier());
  }

  private static void fallsBackToWellKnownMetadataAndOpenIdDiscovery() throws Exception {
    FakeOAuthTransport transport = new FakeOAuthTransport();
    transport.gets.put(RESOURCE, new NgrokOAuthTransport.Response(404, "text/plain", ""));
    transport.gets.put(METADATA_URL, resourceMetadata());
    transport.gets.put(
        ISSUER + "/.well-known/oauth-authorization-server",
        new NgrokOAuthTransport.Response(404, "text/plain", ""));
    transport.gets.put(
        ISSUER + "/.well-known/openid-configuration", authorizationServerMetadata(true));
    NgrokOAuthClient client = client(transport, "http://127.0.0.1:18787/oauth/callback");

    NgrokOAuthClient.PendingAuthorization pending = client.beginAuthorization();

    assertEquals(AUTHORIZATION_ENDPOINT, pending.authorizationUri().toString().split("\\?")[0]);
    assertEquals(
        List.of(
            RESOURCE,
            METADATA_URL,
            ISSUER + "/.well-known/oauth-authorization-server",
            ISSUER + "/.well-known/openid-configuration"),
        transport.getRequests);
  }

  private static void rejectsInvalidDiscoveryAndMissingPkceSupport() {
    FakeOAuthTransport wrongResource = new FakeOAuthTransport();
    wrongResource.gets.put(RESOURCE, new NgrokOAuthTransport.Response(404, "text/plain", ""));
    wrongResource.gets.put(
        METADATA_URL,
        json(
            200,
            Map.of(
                "resource",
                "https://evil.example/mcp",
                "authorization_servers",
                List.of(ISSUER),
                "scopes_supported",
                List.of("ngrok:usage:read", "ngrok:limits:read"))));
    expectIoContains(
        () -> client(wrongResource, "http://127.0.0.1:18787/oauth/callback").beginAuthorization(),
        "resource");

    FakeOAuthTransport missingPkce = new FakeOAuthTransport();
    missingPkce.gets.put(
        RESOURCE,
        new NgrokOAuthTransport.Response(
            401,
            "text/plain",
            "Unauthorized",
            Map.of("WWW-Authenticate", "Bearer resource_metadata=\"" + METADATA_URL + "\"")));
    missingPkce.gets.put(METADATA_URL, resourceMetadata());
    missingPkce.gets.put(
        ISSUER + "/.well-known/oauth-authorization-server",
        json(
            200,
            Map.of(
                "issuer",
                ISSUER,
                "authorization_endpoint",
                AUTHORIZATION_ENDPOINT,
                "token_endpoint",
                TOKEN_ENDPOINT,
                "response_types_supported",
                List.of("code"),
                "grant_types_supported",
                List.of("authorization_code", "refresh_token"),
                "token_endpoint_auth_methods_supported",
                List.of("none"))));
    expectIoContains(
        () -> client(missingPkce, "http://127.0.0.1:18787/oauth/callback").beginAuthorization(),
        "S256");
  }

  private static void completesAuthorizationWithValidatedStateAndPkceVerifier() throws Exception {
    FakeOAuthTransport transport = discoveryTransport(true);
    transport.formResponses.put(
        TOKEN_ENDPOINT,
        json(
            200,
            Map.of(
                "access_token",
                ACCESS_TOKEN,
                "token_type",
                "Bearer",
                "expires_in",
                900L,
                "refresh_token",
                REFRESH_TOKEN,
                "scope",
                "ngrok:usage:read ngrok:limits:read")));
    NgrokOAuthClient client = client(transport, "http://127.0.0.1:18787/oauth/callback");
    NgrokOAuthClient.PendingAuthorization pending = client.beginAuthorization();

    OAuthTokens tokens =
        client.completeAuthorization(
            pending,
            "http://127.0.0.1:18787/oauth/callback?code=fake-code&state=" + pending.state());

    assertEquals(ACCESS_TOKEN, tokens.accessToken());
    assertEquals(Optional.of(REFRESH_TOKEN), tokens.refreshToken());
    assertEquals(NOW + 900_000L, tokens.expiresAtMillis());
    assertEquals(Optional.of("ngrok:usage:read ngrok:limits:read"), tokens.scope());
    assertEquals(1, transport.formRequests.size());
    FormRequest request = transport.formRequests.get(0);
    assertEquals(TOKEN_ENDPOINT, request.url());
    assertEquals("authorization_code", request.form().get("grant_type"));
    assertEquals("fake-code", request.form().get("code"));
    assertEquals("http://127.0.0.1:18787/oauth/callback", request.form().get("redirect_uri"));
    assertEquals(CLIENT_ID, request.form().get("client_id"));
    assertEquals(pending.codeVerifier(), request.form().get("code_verifier"));
    assertEquals(RESOURCE, request.form().get("resource"));
  }

  private static void rejectsCallbackStateErrorsDuplicatesAndOAuthErrors() throws Exception {
    FakeOAuthTransport transport = discoveryTransport(true);
    NgrokOAuthClient client = client(transport, "http://127.0.0.1:18787/oauth/callback");
    NgrokOAuthClient.PendingAuthorization pending = client.beginAuthorization();

    expectIoContains(
        () ->
            client.completeAuthorization(
                pending, "http://127.0.0.1:18787/oauth/callback?code=fake-code&state=wrong"),
        "state");
    expectIoContains(
        () ->
            client.completeAuthorization(
                pending,
                "http://127.0.0.1:18787/oauth/callback?code=a&code=b&state=" + pending.state()),
        "duplicate");
    expectIoContains(
        () ->
            client.completeAuthorization(
                pending,
                "http://127.0.0.1:18787/oauth/callback?error=access_denied&state="
                    + pending.state()),
        "access_denied");
    assertEquals(0, transport.formRequests.size());

    transport.formResponses.put(
        TOKEN_ENDPOINT,
        json(
            400,
            Map.of(
                "error",
                "invalid_grant",
                "error_description",
                "authorization code expired " + ACCESS_TOKEN)));
    IOException failure =
        expectIo(() ->
            client.completeAuthorization(
                pending,
                "http://127.0.0.1:18787/oauth/callback?code=fake-code&state=" + pending.state()));
    assertContains("invalid_grant", String.valueOf(failure.getMessage()));
    assertNotContains(String.valueOf(failure.getMessage()), ACCESS_TOKEN);
    assertTrue(failure instanceof NgrokOAuthException);
    assertEquals("invalid_grant", ((NgrokOAuthException) failure).errorCode());
  }

  private static void refreshesTokensAndRotatesRefreshToken() throws Exception {
    FakeOAuthTransport transport = discoveryTransport(true);
    transport.formResponses.put(
        TOKEN_ENDPOINT,
        json(
            200,
            Map.of(
                "access_token",
                NEW_ACCESS_TOKEN,
                "token_type",
                "bearer",
                "expires_in",
                900L,
                "refresh_token",
                NEW_REFRESH_TOKEN)));
    NgrokOAuthClient client = client(transport, "http://127.0.0.1:18787/oauth/callback");
    OAuthTokens current =
        new OAuthTokens(
            ACCESS_TOKEN,
            Optional.of(REFRESH_TOKEN),
            NOW - 1000L,
            Optional.of("ngrok:usage:read ngrok:limits:read"));

    OAuthTokens refreshed = client.refresh(current);

    assertEquals(NEW_ACCESS_TOKEN, refreshed.accessToken());
    assertEquals(Optional.of(NEW_REFRESH_TOKEN), refreshed.refreshToken());
    assertEquals(NOW + 900_000L, refreshed.expiresAtMillis());
    assertEquals("refresh_token", transport.formRequests.get(0).form().get("grant_type"));
    assertEquals(REFRESH_TOKEN, transport.formRequests.get(0).form().get("refresh_token"));
    assertEquals(CLIENT_ID, transport.formRequests.get(0).form().get("client_id"));
    assertEquals(RESOURCE, transport.formRequests.get(0).form().get("resource"));

    transport.formResponses.put(
        TOKEN_ENDPOINT,
        json(
            200, Map.of("access_token", ACCESS_TOKEN, "token_type", "Bearer", "expires_in", 600L)));
    OAuthTokens keptRefresh = client.refresh(refreshed);
    assertEquals(Optional.of(NEW_REFRESH_TOKEN), keptRefresh.refreshToken());
    assertEquals(NOW + 600_000L, keptRefresh.expiresAtMillis());

    transport.formResponses.put(TOKEN_ENDPOINT, json(400, Map.of("error", "invalid_grant")));
    IOException rejected = expectIo(() -> client.refresh(keptRefresh));
    assertTrue(rejected instanceof NgrokOAuthException);
    assertEquals("invalid_grant", ((NgrokOAuthException) rejected).errorCode());
    assertNotContains(String.valueOf(rejected.getMessage()), NEW_REFRESH_TOKEN);

    OAuthTokens withoutRefresh = new OAuthTokens(ACCESS_TOKEN, Optional.empty(), NOW + 60_000L);
    expectIoContains(() -> client.refresh(withoutRefresh), "refresh token");
  }

  private static void rejectsMalformedTokenResponsesWithoutLeakingSecrets() throws Exception {
    FakeOAuthTransport transport = discoveryTransport(true);
    NgrokOAuthClient client = client(transport, "http://127.0.0.1:18787/oauth/callback");
    NgrokOAuthClient.PendingAuthorization pending = client.beginAuthorization();
    String callback =
        "http://127.0.0.1:18787/oauth/callback?code=fake-code&state=" + pending.state();

    transport.formResponses.put(
        TOKEN_ENDPOINT,
        json(
            200,
            Map.of(
                "access_token",
                "bad token with spaces",
                "token_type",
                "Bearer",
                "expires_in",
                900L)));
    IOException invalidToken = expectIo(() -> client.completeAuthorization(pending, callback));
    assertNotContains(String.valueOf(invalidToken.getMessage()), "bad token");

    transport.formResponses.put(
        TOKEN_ENDPOINT,
        json(200, Map.of("access_token", ACCESS_TOKEN, "token_type", "mac", "expires_in", 900L)));
    expectIoContains(() -> client.completeAuthorization(pending, callback), "token type");

    transport.formResponses.put(
        TOKEN_ENDPOINT,
        json(200, Map.of("access_token", ACCESS_TOKEN, "token_type", "Bearer", "expires_in", 0L)));
    expectIoContains(() -> client.completeAuthorization(pending, callback), "expires");
  }

  private static void revokesTokensWhenEndpointIsAdvertised() throws Exception {
    FakeOAuthTransport transport = discoveryTransport(true);
    transport.formResponses.put(
        REVOCATION_ENDPOINT, new NgrokOAuthTransport.Response(200, "application/json", "{}"));
    NgrokOAuthClient client = client(transport, "http://127.0.0.1:18787/oauth/callback");
    OAuthTokens tokens = new OAuthTokens(ACCESS_TOKEN, Optional.of(REFRESH_TOKEN), NOW + 60_000L);

    client.revoke(tokens);

    assertEquals(1, transport.formRequests.size());
    FormRequest revoke = transport.formRequests.get(0);
    assertEquals(REVOCATION_ENDPOINT, revoke.url());
    assertEquals(REFRESH_TOKEN, revoke.form().get("token"));
    assertEquals("refresh_token", revoke.form().get("token_type_hint"));
    assertEquals(CLIENT_ID, revoke.form().get("client_id"));

    FakeOAuthTransport noRevoke = discoveryTransport(false);
    OAuthTokens accessOnly =
        new OAuthTokens(ACCESS_TOKEN, Optional.of(REFRESH_TOKEN), NOW + 60_000L);
    client(noRevoke, "http://127.0.0.1:18787/oauth/callback").revoke(accessOnly);
    assertEquals(0, noRevoke.formRequests.size());
  }

  private static void callbackServerAcceptsLoopbackCallbackAndRejectsWrongPath() throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (NgrokOAuthCallbackServer server = new NgrokOAuthCallbackServer(0, "/oauth/callback")) {
      Future<NgrokOAuthCallbackServer.Callback> awaited =
          executor.submit(() -> server.await(Duration.ofSeconds(5)));
      String wrongResponse = sendHttpGet(server.port(), "/wrong?code=abc");
      assertContains("400", wrongResponse.split("\r\n")[0]);
      String response = sendHttpGet(server.port(), "/oauth/callback?code=abc&state=xyz");
      assertContains("200", response.split("\r\n")[0]);
      assertContains("return to phone-router", response);
      NgrokOAuthCallbackServer.Callback callback = awaited.get();
      assertEquals("/oauth/callback?code=abc&state=xyz", callback.target());
      assertEquals("http://127.0.0.1:" + server.port() + "/oauth/callback", server.redirectUri());
    } finally {
      executor.shutdownNow();
    }
  }

  private static void callbackServerTimesOutBoundedly() throws Exception {
    try (NgrokOAuthCallbackServer server = new NgrokOAuthCallbackServer(0, "/oauth/callback")) {
      expectIoContains(() -> server.await(Duration.ofMillis(50)), "timed out");
    }
  }

  private static void flowStoresTokensAndFencesConcurrentCredentialChanges() throws Exception {
    int port = freePort();
    String redirectUri = "http://127.0.0.1:" + port + "/oauth/callback";
    FakeOAuthTransport transport = discoveryTransport(true);
    transport.formResponses.put(
        TOKEN_ENDPOINT,
        json(
            200,
            Map.of(
                "access_token",
                ACCESS_TOKEN,
                "token_type",
                "Bearer",
                "expires_in",
                900L,
                "refresh_token",
                REFRESH_TOKEN)));
    FakeTokenStore store = new FakeTokenStore(Optional.empty());
    NgrokOAuthFlow flow = new NgrokOAuthFlow(client(transport, redirectUri), store, port);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      NgrokOAuthFlow.Pending pending = flow.start();
      Map<String, String> query = parseQuery(pending.authorizationUri().getRawQuery());
      Future<OAuthTokens> completed = executor.submit(() -> pending.await(Duration.ofSeconds(5)));
      sendHttpGet(port, "/oauth/callback?code=fake-code&state=" + query.get("state"));
      OAuthTokens tokens = completed.get();
      assertEquals(ACCESS_TOKEN, tokens.accessToken());
      assertEquals(Optional.of(tokens), store.read());
      assertEquals(1, store.saves);

      NgrokOAuthFlow fenced = new NgrokOAuthFlow(client(transport, redirectUri), store, port);
      NgrokOAuthFlow.Pending second = fenced.start();
      String secondState = parseQuery(second.authorizationUri().getRawQuery()).get("state");
      store.value = Optional.of(new OAuthTokens("other_access", Optional.empty(), NOW + 5000L));
      Future<OAuthTokens> rejected = executor.submit(() -> second.await(Duration.ofSeconds(5)));
      sendHttpGet(port, "/oauth/callback?code=fake-code&state=" + secondState);
      try {
        rejected.get();
        throw new AssertionError("expected changed credentials failure");
      } catch (java.util.concurrent.ExecutionException expected) {
        assertContains("changed", String.valueOf(expected.getCause().getMessage()));
      }
      assertEquals(1, store.saves);
      fenced.close();
    } finally {
      flow.close();
      executor.shutdownNow();
    }
  }

  private static void flowFallsBackToFreeLoopbackPortWhenPreferredPortIsOccupied()
      throws Exception {
    try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      int preferredPort = occupied.getLocalPort();
      FakeOAuthTransport transport = discoveryTransport(true);
      transport.formResponses.put(
          TOKEN_ENDPOINT,
          json(
              200,
              Map.of(
                  "access_token",
                  ACCESS_TOKEN,
                  "token_type",
                  "Bearer",
                  "expires_in",
                  900L,
                  "refresh_token",
                  REFRESH_TOKEN)));
      FakeTokenStore store = new FakeTokenStore(Optional.empty());
      NgrokOAuthFlow flow =
          new NgrokOAuthFlow(
              client(transport, "http://127.0.0.1:18787/oauth/callback"), store, preferredPort);
      ExecutorService executor = Executors.newSingleThreadExecutor();
      try {
        NgrokOAuthFlow.Pending pending = flow.start();
        Map<String, String> query = parseQuery(pending.authorizationUri().getRawQuery());
        int callbackPort = pending.redirectUri().getPort();
        assertTrue(callbackPort > 0 && callbackPort != preferredPort);
        assertEquals(pending.redirectUri().toString(), query.get("redirect_uri"));
        Future<OAuthTokens> completed = executor.submit(() -> pending.await(Duration.ofSeconds(5)));
        sendHttpGet(callbackPort, "/oauth/callback?code=fake-code&state=" + query.get("state"));
        OAuthTokens tokens = completed.get();
        assertEquals(ACCESS_TOKEN, tokens.accessToken());
        assertEquals(1, store.saves);
      } finally {
        flow.close();
        executor.shutdownNow();
      }
    }
  }

  private static FakeOAuthTransport discoveryTransport(boolean withRevocation) {
    FakeOAuthTransport transport = new FakeOAuthTransport();
    transport.gets.put(
        RESOURCE,
        new NgrokOAuthTransport.Response(
            401,
            "text/plain",
            "Unauthorized",
            Map.of("WWW-Authenticate", "Bearer resource_metadata=\"" + METADATA_URL + "\"")));
    transport.gets.put(METADATA_URL, resourceMetadata());
    transport.gets.put(
        ISSUER + "/.well-known/oauth-authorization-server",
        authorizationServerMetadata(withRevocation));
    return transport;
  }

  private static NgrokOAuthTransport.Response resourceMetadata() {
    return json(
        200,
        Map.of(
            "resource",
            RESOURCE,
            "authorization_servers",
            List.of(ISSUER),
            "scopes_supported",
            List.of("ngrok:usage:read", "ngrok:limits:read")));
  }

  private static NgrokOAuthTransport.Response authorizationServerMetadata(boolean withRevocation) {
    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("issuer", ISSUER);
    metadata.put("authorization_endpoint", AUTHORIZATION_ENDPOINT);
    metadata.put("token_endpoint", TOKEN_ENDPOINT);
    if (withRevocation) {
      metadata.put("revocation_endpoint", REVOCATION_ENDPOINT);
    }
    metadata.put("response_types_supported", List.of("code"));
    metadata.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
    metadata.put("token_endpoint_auth_methods_supported", List.of("none"));
    metadata.put("code_challenge_methods_supported", List.of("S256"));
    metadata.put("client_id_metadata_document_supported", true);
    return json(200, metadata);
  }

  private static NgrokOAuthClient client(NgrokOAuthTransport transport, String redirectUri) {
    return new NgrokOAuthClient(
        transport, RESOURCE, CLIENT_ID, redirectUri, () -> NOW, new java.security.SecureRandom());
  }

  private static NgrokOAuthTransport.Response json(int status, Map<String, Object> body) {
    return new NgrokOAuthTransport.Response(
        status, "application/json", Json.stringify(body), Map.of());
  }

  private static Map<String, String> parseQuery(String query) {
    Map<String, String> values = new LinkedHashMap<>();
    if (query == null || query.isEmpty()) {
      return values;
    }
    for (String pair : query.split("&")) {
      int index = pair.indexOf('=');
      String key =
          java.net.URLDecoder.decode(
              index < 0 ? pair : pair.substring(0, index), StandardCharsets.UTF_8);
      String value =
          index < 0
              ? ""
              : java.net.URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8);
      values.put(key, value);
    }
    return values;
  }

  private static String pkceChallenge(String verifier) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(digest.digest(verifier.getBytes(StandardCharsets.US_ASCII)));
  }

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      return socket.getLocalPort();
    }
  }

  private static String sendHttpGet(int port, String target) throws IOException {
    try (Socket socket = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
      socket.setSoTimeout(3000);
      OutputStream output = socket.getOutputStream();
      output.write(
          ("GET " + target + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
              .getBytes(StandardCharsets.US_ASCII));
      output.flush();
      InputStream input = socket.getInputStream();
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static IOException expectIo(ThrowingAction action) {
    try {
      action.run();
      throw new AssertionError("expected IOException");
    } catch (IOException expected) {
      return expected;
    } catch (Exception other) {
      throw new AssertionError("expected IOException but got " + other, other);
    }
  }

  private static void expectIoContains(ThrowingAction action, String part) {
    IOException error = expectIo(action);
    assertContains(part, String.valueOf(error.getMessage()));
  }

  private interface ThrowingAction {
    void run() throws Exception;
  }

  private static final class FakeOAuthTransport implements NgrokOAuthTransport {
    final Map<String, Response> gets = new LinkedHashMap<>();
    final Map<String, Response> formResponses = new LinkedHashMap<>();
    final List<String> getRequests = new ArrayList<>();
    final List<FormRequest> formRequests = new ArrayList<>();

    @Override
    public Response get(String url) throws IOException {
      getRequests.add(url);
      Response response = gets.get(url);
      if (response == null) {
        throw new IOException("unexpected GET " + url);
      }
      return response;
    }

    @Override
    public Response postForm(String url, Map<String, String> form) throws IOException {
      Map<String, String> copy = new LinkedHashMap<>(form);
      formRequests.add(new FormRequest(url, copy));
      Response response = formResponses.get(url);
      if (response == null) {
        throw new IOException("unexpected POST " + url);
      }
      return response;
    }
  }

  private record FormRequest(String url, Map<String, String> form) {}

  private static final class FakeTokenStore implements OAuthTokenStore {
    Optional<OAuthTokens> value;
    int saves;
    int clears;

    FakeTokenStore(Optional<OAuthTokens> value) {
      this.value = value;
    }

    @Override
    public Optional<OAuthTokens> read() {
      return value;
    }

    @Override
    public void save(OAuthTokens tokens) {
      value = Optional.of(tokens);
      saves++;
    }

    @Override
    public void clear() {
      value = Optional.empty();
      clears++;
    }
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertTrue(boolean condition) {
    if (!condition) {
      throw new AssertionError("expected true");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
