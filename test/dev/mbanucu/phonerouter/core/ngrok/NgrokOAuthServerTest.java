package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JVM integration test: real HTTPS OAuth transport against a loopback fake authorization server.
 */
public final class NgrokOAuthServerTest {
  private static final String ACCESS_TOKEN = "fake_server_access_token_1234567890";
  private static final String REFRESH_TOKEN = "fake_server_refresh_token_1234567890";
  private static final long NOW = 1_800_000_000_000L;

  public static void main(String[] args) throws Exception {
    discoversAuthorizesRefreshesAndRevokesOverRealTransport();
    transportDoesNotFollowRedirectsOrSendCookies();
    System.out.println("PASS NgrokOAuthServerTest");
  }

  private static void discoversAuthorizesRefreshesAndRevokesOverRealTransport() throws Exception {
    List<RecordedRequest> seen = new ArrayList<>();
    HttpServer.Handler handler =
        request -> {
          seen.add(
              new RecordedRequest(
                  request.method(), request.target(), request.headers(), request.bodyText()));
          String base = "http://127.0.0.1:" + request.header("Host").split(":")[1];
          return switch (request.path()) {
            case "/mcp" ->
                new Response(
                    401,
                    Map.of(
                        "Content-Type",
                        "text/plain",
                        "WWW-Authenticate",
                        "Bearer resource_metadata=\""
                            + base
                            + "/.well-known/oauth-protected-resource/mcp\""),
                    "Unauthorized".getBytes(StandardCharsets.UTF_8));
            case "/.well-known/oauth-protected-resource/mcp" ->
                json(
                    200,
                    Map.of(
                        "resource",
                        base + "/mcp",
                        "authorization_servers",
                        List.of(base),
                        "scopes_supported",
                        List.of("ngrok:usage:read", "ngrok:limits:read")));
            case "/.well-known/oauth-authorization-server" ->
                json(
                    200,
                    Map.of(
                        "issuer",
                        base,
                        "authorization_endpoint",
                        base + "/authorize",
                        "token_endpoint",
                        base + "/token",
                        "revocation_endpoint",
                        base + "/revoke",
                        "response_types_supported",
                        List.of("code"),
                        "grant_types_supported",
                        List.of("authorization_code", "refresh_token"),
                        "token_endpoint_auth_methods_supported",
                        List.of("none"),
                        "code_challenge_methods_supported",
                        List.of("S256"),
                        "client_id_metadata_document_supported",
                        true));
            case "/token" -> {
              Map<String, String> form = parseForm(request.bodyText());
              if ("refresh_token".equals(form.get("grant_type"))) {
                yield json(
                    200,
                    Map.of(
                        "access_token",
                        ACCESS_TOKEN + "_refreshed",
                        "token_type",
                        "Bearer",
                        "expires_in",
                        900L,
                        "refresh_token",
                        REFRESH_TOKEN + "_rotated"));
              }
              yield json(
                  200,
                  Map.of(
                      "access_token",
                      ACCESS_TOKEN,
                      "token_type",
                      "Bearer",
                      "expires_in",
                      900L,
                      "refresh_token",
                      REFRESH_TOKEN));
            }
            case "/revoke" -> json(200, Map.of());
            default -> Response.text(404, "missing");
          };
        };
    try (HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      server.start();
      String base = "http://127.0.0.1:" + server.port();
      NgrokOAuthClient client =
          new NgrokOAuthClient(
              new HttpsNgrokOAuthTransport(),
              base + "/mcp",
              "https://example.test/client.json",
              "http://127.0.0.1:18787/oauth/callback",
              () -> NOW,
              new java.security.SecureRandom());

      NgrokOAuthClient.PendingAuthorization pending = client.beginAuthorization();
      String state = query(pending.authorizationUri().getRawQuery()).get("state");
      OAuthTokens tokens =
          client.completeAuthorization(
              pending, "http://127.0.0.1:18787/oauth/callback?code=server-code&state=" + state);
      assertEquals(ACCESS_TOKEN, tokens.accessToken());
      assertEquals(NOW + 900_000L, tokens.expiresAtMillis());
      OAuthTokens refreshed = client.refresh(tokens);
      assertEquals(ACCESS_TOKEN + "_refreshed", refreshed.accessToken());
      assertEquals(REFRESH_TOKEN + "_rotated", refreshed.refreshToken().orElseThrow());
      client.revoke(refreshed);

      RecordedRequest tokenRequest =
          seen.stream().filter(entry -> entry.path().equals("/token")).findFirst().orElseThrow();
      assertEquals("application/x-www-form-urlencoded", tokenRequest.header("Content-Type"));
      Map<String, String> form = parseForm(tokenRequest.body());
      assertEquals("authorization_code", form.get("grant_type"));
      assertEquals("server-code", form.get("code"));
      RecordedRequest revokeRequest =
          seen.stream().filter(entry -> entry.path().equals("/revoke")).findFirst().orElseThrow();
      Map<String, String> revoke = parseForm(revokeRequest.body());
      assertEquals(REFRESH_TOKEN + "_rotated", revoke.get("token"));
      assertEquals("refresh_token", revoke.get("token_type_hint"));
      for (RecordedRequest request : seen) {
        assertEquals(null, request.header("Cookie"));
      }
    }
  }

  private static void transportDoesNotFollowRedirectsOrSendCookies() throws Exception {
    HttpServer.Handler handler =
        request ->
            new Response(
                302,
                Map.of(
                    "Location", "http://127.0.0.1:1/elsewhere",
                    "Content-Type", "text/plain"),
                "moved".getBytes(StandardCharsets.UTF_8));
    try (HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      server.start();
      HttpsNgrokOAuthTransport transport = new HttpsNgrokOAuthTransport();
      NgrokOAuthTransport.Response response =
          transport.get("http://127.0.0.1:" + server.port() + "/redirect");
      assertEquals(302, response.status());
      assertEquals("moved", response.body());
      NgrokOAuthTransport.Response posted =
          transport.postForm(
              "http://127.0.0.1:" + server.port() + "/redirect",
              Map.of("grant_type", "refresh_token", "refresh_token", REFRESH_TOKEN));
      assertEquals(302, posted.status());
    }
  }

  private static Response json(int status, Map<String, Object> body) {
    return new Response(
        status,
        Map.of("Content-Type", "application/json"),
        Json.stringify(body).getBytes(StandardCharsets.UTF_8));
  }

  private static Map<String, String> parseForm(String body) {
    Map<String, String> form = new LinkedHashMap<>();
    for (String pair : body.split("&")) {
      if (pair.isEmpty()) {
        continue;
      }
      int index = pair.indexOf('=');
      String key = index < 0 ? pair : pair.substring(0, index);
      String value = index < 0 ? "" : pair.substring(index + 1);
      form.put(
          URLDecoder.decode(key, StandardCharsets.UTF_8),
          URLDecoder.decode(value, StandardCharsets.UTF_8));
    }
    return form;
  }

  private static Map<String, String> query(String raw) {
    Map<String, String> values = new LinkedHashMap<>();
    if (raw == null) {
      return values;
    }
    for (String pair : raw.split("&")) {
      int index = pair.indexOf('=');
      String key =
          URLDecoder.decode(index < 0 ? pair : pair.substring(0, index), StandardCharsets.UTF_8);
      String value =
          index < 0 ? "" : URLDecoder.decode(pair.substring(index + 1), StandardCharsets.UTF_8);
      values.put(key, value);
    }
    return values;
  }

  private record RecordedRequest(
      String method, String target, Map<String, String> headers, String body) {
    String path() {
      int query = target.indexOf('?');
      return query < 0 ? target : target.substring(0, query);
    }

    String header(String name) {
      for (Map.Entry<String, String> entry : headers.entrySet()) {
        if (entry.getKey().equalsIgnoreCase(name)) {
          return entry.getValue();
        }
      }
      return null;
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
