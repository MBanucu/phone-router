package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for the directory bearer-token middleware on protected HTTP paths. */
public final class TokenAuthTest {
  public static void main(String[] args) throws Exception {
    adminPathWithoutTokenReturnsUnauthorized();
    queryStringOnProtectedPathStillRequiresToken();
    wrongTokenReturnsUnauthorized();
    malformedAuthorizationHeaderReturnsUnauthorized();
    validTokenReachesProtectedHandler();
    lowercaseBearerSchemeIsAccepted();
    resolvePathIsExemptFromDirectoryAuth();
    agentPathIsExemptFromDirectoryAuth();
    eventsPathIsExemptFromDirectoryAuth();
    healthPathStaysPublic();
    similarPathOutsideProtectedPrefixesStaysPublic();
    unauthorizedResponseDisclosesNothing();
    failedAdminAuthBurstIsThrottled();
    validTokenStillReachesAdminWhileThrottled();
    System.out.println("PASS TokenAuthTest");
  }

  private static void adminPathWithoutTokenReturnsUnauthorized() throws Exception {
    assertUnauthorized(send(handler(), "GET", "/_admin/routes", Collections.emptyMap()));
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
    HttpServer.Handler handler = handler();
    Response basic = send(handler, "GET", "/_admin/routes", Map.of("Authorization", "Basic abc"));
    Response bearerOnly = send(handler, "GET", "/_admin/routes", Map.of("Authorization", "Bearer"));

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

  private static void resolvePathIsExemptFromDirectoryAuth() throws Exception {
    Response response = send(handler(), "GET", "/_resolve/herdr", Collections.emptyMap());

    assertEquals(200, response.status());
    assertEquals("handled /_resolve/herdr", bodyText(response));
  }

  private static void agentPathIsExemptFromDirectoryAuth() throws Exception {
    Response response = send(handler(), "GET", "/_agent", Collections.emptyMap());

    assertEquals(200, response.status());
    assertEquals("handled /_agent", bodyText(response));
  }

  private static void eventsPathIsExemptFromDirectoryAuth() throws Exception {
    Response response = send(handler(), "GET", "/_events", Collections.emptyMap());

    assertEquals(200, response.status());
    assertEquals("handled /_events", bodyText(response));
  }

  private static void healthPathStaysPublic() throws Exception {
    Response response = send(handler(), "GET", "/_health", Collections.emptyMap());

    assertEquals(200, response.status());
  }

  private static void similarPathOutsideProtectedPrefixesStaysPublic() throws Exception {
    Response response = send(handler(), "GET", "/_administer", Collections.emptyMap());

    assertEquals(200, response.status());
  }

  private static void unauthorizedResponseDisclosesNothing() throws Exception {
    Response response = send(handler(), "GET", "/_admin/routes", Collections.emptyMap());

    assertUnauthorized(response);
    assertEquals("Unauthorized", bodyText(response));
  }

  private static void failedAdminAuthBurstIsThrottled() throws Exception {
    AtomicLong clock = new AtomicLong();
    Fixture fixture = new Fixture(throttle(10, 2, clock));
    assertUnauthorized(fixture.sendWrongToken());
    assertUnauthorized(fixture.sendWrongToken());

    Response limited = fixture.sendWrongToken();

    assertEquals(429, limited.status());
    assertEquals("2", limited.headers().get("Retry-After"));
    assertEquals("Too Many Requests", bodyText(limited));
  }

  private static void validTokenStillReachesAdminWhileThrottled() throws Exception {
    AtomicLong clock = new AtomicLong();
    Fixture fixture = new Fixture(throttle(10, 1, clock));
    assertUnauthorized(fixture.sendWrongToken());
    Response limited = fixture.sendWrongToken();
    assertEquals(429, limited.status());

    Response response =
        fixture.send(
            "GET", "/_admin/routes", Map.of("Authorization", "Bearer " + fixture.rawToken()));

    assertEquals(200, response.status());
    assertEquals("handled /_admin/routes", bodyText(response));
  }

  private static FailedAuthThrottle throttle(
      long globalBurst, long identityBurst, AtomicLong clock) {
    return new FailedAuthThrottle(
        new TokenBucketRateLimiter((int) globalBurst, 1.0, clock::get),
        new TokenBucketRateLimiter((int) identityBurst, 0.5, clock::get));
  }

  private static Response send(
      HttpServer.Handler handler, String method, String target, Map<String, String> headers)
      throws Exception {
    return handler.handle(new Request(method, target, headers, new byte[0]));
  }

  private static HttpServer.Handler handler() {
    return new Fixture().middleware();
  }

  private static final class Fixture {
    private final GadgetToken gadgetToken = GadgetToken.generate();
    private final FailedAuthThrottle throttle;

    Fixture() {
      this(new FailedAuthThrottle());
    }

    Fixture(FailedAuthThrottle throttle) {
      this.throttle = throttle;
    }

    HttpServer.Handler middleware() {
      HttpServer.Handler delegate =
          request ->
              Response.text(
                  200, "text/plain; charset=utf-8", "handled " + pathOf(request.target()));
      return new TokenAuth(delegate, verifier(), throttle);
    }

    TokenVerifier verifier() {
      return candidate -> GadgetToken.verify(candidate, gadgetToken.tokenHash());
    }

    String rawToken() {
      return gadgetToken.token();
    }

    Response send(String method, String target, Map<String, String> headers) throws Exception {
      return middleware().handle(new Request(method, target, headers, new byte[0]));
    }

    Response sendWrongToken() throws Exception {
      return middleware()
          .handle(
              new Request(
                  "GET",
                  "/_admin/routes",
                  Map.of("Authorization", "Bearer wrong-token"),
                  new byte[0]));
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
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
