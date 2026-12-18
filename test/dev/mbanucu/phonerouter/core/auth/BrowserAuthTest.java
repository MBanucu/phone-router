package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the browser session guard on directory redirect paths. */
public final class BrowserAuthTest {
  public static void main(String[] args) throws Exception {
    unknownPathReachesDelegate();
    publicRouteReachesDelegateWithoutSession();
    nonPublicRoutesRequireSession();
    protectedRouteWithoutSessionLooksNotFound();
    queryStringDoesNotBypassGuard();
    protectedDeepPathLooksNotFound();
    publicDeepPathReachesDelegateWithoutSession();
    unknownCookieLooksNotFound();
    expiredSessionLooksNotFound();
    validSessionReachesDelegate();
    System.out.println("PASS BrowserAuthTest");
  }

  private static void unknownPathReachesDelegate() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("GET", "/missing", Collections.emptyMap());

    assertEquals(200, response.status());
    assertEquals("handled /missing", bodyText(response));
    assertTrue(fixture.delegateCalled());
  }

  private static void publicRouteReachesDelegateWithoutSession() throws Exception {
    Fixture fixture = new Fixture();
    fixture.allow("/open", AuthMode.PUBLIC);

    Response response = fixture.send("GET", "/open", Collections.emptyMap());

    assertEquals(200, response.status());
    assertEquals("handled /open", bodyText(response));
    assertTrue(fixture.delegateCalled());
  }

  private static void nonPublicRoutesRequireSession() throws Exception {
    for (AuthMode authMode : AuthMode.values()) {
      if (authMode == AuthMode.PUBLIC) {
        continue;
      }
      Fixture fixture = new Fixture();
      String path = "/" + authMode.wireValue();
      fixture.allow(path, authMode);

      Response response = fixture.send("GET", path, Collections.emptyMap());

      assertEquals(404, response.status());
      assertEquals("text/plain; charset=utf-8", response.headers().get("Content-Type"));
      assertEquals("Not Found", bodyText(response));
      assertTrue(!fixture.delegateCalled());
    }
  }

  private static void protectedRouteWithoutSessionLooksNotFound() throws Exception {
    Fixture fixture = new Fixture();
    fixture.allow("/secret", AuthMode.GATEWAY_LOGIN);

    Response response = fixture.send("GET", "/secret", Collections.emptyMap());

    assertNotFound(response);
    assertTrue(!fixture.delegateCalled());
  }

  private static void queryStringDoesNotBypassGuard() throws Exception {
    Fixture fixture = new Fixture();
    fixture.allow("/secret", AuthMode.GATEWAY_LOGIN);

    Response response = fixture.send("GET", "/secret?next=1", Collections.emptyMap());

    assertNotFound(response);
    assertTrue(!fixture.delegateCalled());
  }

  private static void protectedDeepPathLooksNotFound() throws Exception {
    Fixture fixture = new Fixture();
    fixture.allow("/secret", AuthMode.GATEWAY_LOGIN);

    Response response = fixture.send("GET", "/secret/docs?tab=1", Collections.emptyMap());

    assertNotFound(response);
    assertTrue(!fixture.delegateCalled());
  }

  private static void publicDeepPathReachesDelegateWithoutSession() throws Exception {
    Fixture fixture = new Fixture();
    fixture.allow("/open", AuthMode.PUBLIC);

    Response response = fixture.send("GET", "/open/docs", Collections.emptyMap());

    assertEquals(200, response.status());
    assertEquals("handled /open/docs", bodyText(response));
    assertTrue(fixture.delegateCalled());
  }

  private static void unknownCookieLooksNotFound() throws Exception {
    Fixture fixture = new Fixture();
    fixture.allow("/secret", AuthMode.GATEWAY_LOGIN);

    Response response =
        fixture.send("GET", "/secret", Map.of("Cookie", SessionCookie.NAME + "=unknown-session"));

    assertNotFound(response);
    assertTrue(!fixture.delegateCalled());
  }

  private static void expiredSessionLooksNotFound() throws Exception {
    Fixture fixture = new Fixture();
    fixture.allow("/secret", AuthMode.GATEWAY_LOGIN);
    String session = fixture.sessions().create();
    fixture.clock().advance(Duration.ofMinutes(11));

    Response response =
        fixture.send("GET", "/secret", Map.of("Cookie", SessionCookie.NAME + "=" + session));

    assertNotFound(response);
    assertTrue(!fixture.delegateCalled());
  }

  private static void validSessionReachesDelegate() throws Exception {
    Fixture fixture = new Fixture();
    fixture.allow("/secret", AuthMode.GATEWAY_LOGIN);
    String session = fixture.sessions().create();

    Response response =
        fixture.send(
            "GET",
            "/secret",
            Map.of("Cookie", "theme=dark; " + SessionCookie.NAME + "=" + session));

    assertEquals(200, response.status());
    assertEquals("handled /secret", bodyText(response));
    assertTrue(fixture.delegateCalled());
  }

  private static void assertNotFound(Response response) {
    assertEquals(404, response.status());
    assertEquals("text/plain; charset=utf-8", response.headers().get("Content-Type"));
    assertEquals("Not Found", bodyText(response));
  }

  private static final class Fixture {
    private final MutableClock clock = new MutableClock(1_000_000L);
    private final SessionStore sessions = new SessionStore(Duration.ofMinutes(10), clock);
    private final Map<String, AuthMode> authByPath = new HashMap<>();
    private boolean delegateCalled;

    void allow(String path, AuthMode authMode) {
      authByPath.put(path, authMode);
    }

    BrowserAuth guard() {
      HttpServer.Handler delegate =
          request -> {
            delegateCalled = true;
            return Response.text(200, "text/plain; charset=utf-8", "handled " + request.path());
          };
      return new BrowserAuth(delegate, path -> Optional.ofNullable(authByPath.get(path)), sessions);
    }

    SessionStore sessions() {
      return sessions;
    }

    MutableClock clock() {
      return clock;
    }

    boolean delegateCalled() {
      return delegateCalled;
    }

    Response send(String method, String target, Map<String, String> headers) throws Exception {
      return guard().handle(new Request(method, target, headers, new byte[0]));
    }
  }

  private static final class MutableClock extends Clock {
    private long millis;

    MutableClock(long millis) {
      this.millis = millis;
    }

    void advance(Duration duration) {
      millis += duration.toMillis();
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis);
    }
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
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
