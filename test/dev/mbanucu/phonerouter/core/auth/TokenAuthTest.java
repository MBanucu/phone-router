package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;

/** JVM tests for the bearer-token auth middleware on protected HTTP paths. */
public final class TokenAuthTest {
  public static void main(String[] args) throws Exception {
    adminPathWithoutTokenReturnsUnauthorized();
    resolvePathWithoutTokenReturnsUnauthorized();
    agentPathWithoutTokenReturnsUnauthorized();
    eventsPathWithoutTokenReturnsUnauthorized();
    queryStringOnProtectedPathStillRequiresToken();
    wrongTokenReturnsUnauthorized();
    malformedAuthorizationHeaderReturnsUnauthorized();
    validTokenReachesProtectedHandler();
    lowercaseBearerSchemeIsAccepted();
    healthPathStaysPublic();
    similarPathOutsideProtectedPrefixesStaysPublic();
    unauthorizedResponseDisclosesNothing();
    System.out.println("PASS TokenAuthTest");
  }

  private static void adminPathWithoutTokenReturnsUnauthorized() throws Exception {
    assertUnauthorized(send(handler(), "GET", "/_admin/routes", Collections.emptyMap()));
  }

  private static void resolvePathWithoutTokenReturnsUnauthorized() throws Exception {
    assertUnauthorized(send(handler(), "GET", "/_resolve/herdr", Collections.emptyMap()));
  }

  private static void agentPathWithoutTokenReturnsUnauthorized() throws Exception {
    assertUnauthorized(send(handler(), "GET", "/_agent", Collections.emptyMap()));
  }

  private static void eventsPathWithoutTokenReturnsUnauthorized() throws Exception {
    assertUnauthorized(send(handler(), "GET", "/_events", Collections.emptyMap()));
  }

  private static void queryStringOnProtectedPathStillRequiresToken() throws Exception {
    assertUnauthorized(send(handler(), "GET", "/_admin/routes?limit=1", Collections.emptyMap()));
  }

  private static void wrongTokenReturnsUnauthorized() throws Exception {
    Response response =
        send(handler(), "GET", "/_admin/routes", Map.of("Authorization", "Bearer wrong-token"));

    assertUnauthorized(response);
  }

  private static void malformedAuthorizationHeaderReturnsUnauthorized() throws Exception {
    Response basic =
        send(handler(), "GET", "/_admin/routes", Map.of("Authorization", "Basic abc"));
    Response bearerOnly =
        send(handler(), "GET", "/_admin/routes", Map.of("Authorization", "Bearer"));

    assertUnauthorized(basic);
    assertUnauthorized(bearerOnly);
  }

  private static void validTokenReachesProtectedHandler() throws Exception {
    Fixture fixture = new Fixture();
    Response response =
        fixture.send(
            "GET", "/_admin/routes", Map.of("Authorization", "Bearer " + fixture.rawToken()));

    assertEquals(200, response.status());
    assertEquals("handled /_admin/routes", bodyText(response));
  }

  private static void lowercaseBearerSchemeIsAccepted() throws Exception {
    Fixture fixture = new Fixture();
    Response response =
        fixture.send(
            "GET", "/_admin/routes", Map.of("Authorization", "bearer " + fixture.rawToken()));

    assertEquals(200, response.status());
  }

  private static void healthPathStaysPublic() throws Exception {
    Response response =
        send(handler(), "GET", "/_health", Collections.emptyMap());

    assertEquals(200, response.status());
  }

  private static void similarPathOutsideProtectedPrefixesStaysPublic() throws Exception {
    Response response =
        send(handler(), "GET", "/_administer", Collections.emptyMap());

    assertEquals(200, response.status());
  }

  private static void unauthorizedResponseDisclosesNothing() throws Exception {
    Response response = send(handler(), "GET", "/_admin/routes", Collections.emptyMap());

    assertUnauthorized(response);
    assertEquals("Unauthorized", bodyText(response));
  }

  private static Response send(
      HttpServer.Handler handler, String method, String target, Map<String, String> headers)
      throws Exception {
    return handler.handle(
        new Request(method, target, headers, new byte[0]));
  }

  private static HttpServer.Handler handler() {
    return new Fixture().middleware();
  }

  private static final class Fixture {
    private final GadgetToken gadgetToken = GadgetToken.generate();

    HttpServer.Handler middleware() {
      HttpServer.Handler delegate =
          request ->
              Response.text(
                  200, "text/plain; charset=utf-8", "handled " + pathOf(request.target()));
      return new TokenAuth(
          delegate, candidate -> GadgetToken.verify(candidate, gadgetToken.tokenHash()));
    }

    String rawToken() {
      return gadgetToken.token();
    }

    Response send(String method, String target, Map<String, String> headers) throws Exception {
      return middleware().handle(new Request(method, target, headers, new byte[0]));
    }

    private static String pathOf(String target) {
      int queryStart = target.indexOf('?');
      return queryStart < 0 ? target : target.substring(0, queryStart);
    }
  }

  private static void assertUnauthorized(Response response) {
    assertEquals(401, response.status());
    assertEquals("Bearer", response.headers().get("WWW-Authenticate"));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
