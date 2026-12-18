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

/** JVM tests for the directory login page and session cookie issuing. */
public final class LoginPageTest {
  private static final String HTML_TYPE = "text/html; charset=utf-8";

  public static void main(String[] args) throws Exception {
    getLoginPageReturnsForm();
    getLoginPageEmbedsSafeNextInForm();
    getLoginPageEscapesNextInForm();
    validTokenSetsSessionCookieAndRedirects();
    wrongTokenReturnsUnauthorizedWithoutCookie();
    missingTokenReturnsUnauthorizedWithoutCookie();
    malformedFormBodyReturnsBadRequest();
    loginRedirectsToSafeNext();
    unsafeNextFallsBackToRoot();
    otherLoginMethodReturnsMethodNotAllowed();
    unrelatedPathDelegates();
    repeatedFailedLoginsAreThrottled();
    validLoginStillSucceedsWhileThrottled();
    nonLoopbackLoginMarksSessionCookieSecure();
    loopbackLoginAlsoMarksSessionCookieSecure();
    System.out.println("PASS LoginPageTest");
  }

  private static void getLoginPageReturnsForm() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("GET", "/_login", "");

    assertEquals(200, response.status());
    assertEquals(HTML_TYPE, response.headers().get("Content-Type"));
    assertContains(bodyText(response), "<form");
    assertContains(bodyText(response), "action=\"/_login\"");
    assertContains(bodyText(response), "name=\"token\"");
  }

  private static void getLoginPageEmbedsSafeNextInForm() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("GET", "/_login?next=%2Fherdr", "");

    assertContains(bodyText(response), "name=\"next\" value=\"/herdr\"");
  }

  private static void getLoginPageEscapesNextInForm() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("GET", "/_login?next=%2Fherdr%3Fa%3D1%26b%3D2", "");

    assertContains(bodyText(response), "value=\"/herdr?a=1&amp;b=2\"");
  }

  private static void validTokenSetsSessionCookieAndRedirects() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("POST", "/_login", "token=" + fixture.rawToken());

    assertEquals(303, response.status());
    assertEquals("/", response.headers().get("Location"));
    String setCookie = response.headers().get("Set-Cookie");
    assertTrue(setCookie != null);
    assertContains(setCookie, SessionCookie.NAME + "=");
    assertContains(setCookie, "Path=/");
    assertContains(setCookie, "HttpOnly");
    assertContains(setCookie, "Secure");
    assertContains(setCookie, "SameSite=Lax");
    assertContains(setCookie, "Max-Age=" + fixture.sessions().lifetimeSeconds());
    assertTrue(fixture.sessions().isValid(sessionTokenFrom(setCookie)));
  }

  private static void wrongTokenReturnsUnauthorizedWithoutCookie() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("POST", "/_login", "token=wrong-token");

    assertEquals(401, response.status());
    assertEquals(null, response.headers().get("Set-Cookie"));
    assertEquals(HTML_TYPE, response.headers().get("Content-Type"));
    assertContains(bodyText(response), "name=\"token\"");
  }

  private static void missingTokenReturnsUnauthorizedWithoutCookie() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("POST", "/_login", "");

    assertEquals(401, response.status());
    assertEquals(null, response.headers().get("Set-Cookie"));
  }

  private static void malformedFormBodyReturnsBadRequest() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("POST", "/_login", "token=%ZZ");

    assertEquals(400, response.status());
    assertEquals(null, response.headers().get("Set-Cookie"));
  }

  private static void loginRedirectsToSafeNext() throws Exception {
    Fixture fixture = new Fixture();

    Response response =
        fixture.send("POST", "/_login", "token=" + fixture.rawToken() + "&next=%2Fherdr%3Ftab%3D1");

    assertEquals(303, response.status());
    assertEquals("/herdr?tab=1", response.headers().get("Location"));
  }

  private static void unsafeNextFallsBackToRoot() throws Exception {
    Fixture fixture = new Fixture();
    String[] unsafeTargets = {
      "%2F%2Fevil.example",
      "https%3A%2F%2Fevil.example",
      "%2F%5Cevil",
      "%2Fherdr%0d%0aSet-Cookie%3Ax%3Dy",
      "%2F%3Cscript%3E"
    };

    for (String target : unsafeTargets) {
      Response response =
          fixture.send("POST", "/_login", "token=" + fixture.rawToken() + "&next=" + target);

      assertEquals(303, response.status());
      assertEquals("/", response.headers().get("Location"));
    }
  }

  private static void otherLoginMethodReturnsMethodNotAllowed() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("PUT", "/_login", "");

    assertEquals(405, response.status());
    assertEquals("GET, POST", response.headers().get("Allow"));
  }

  private static void repeatedFailedLoginsAreThrottled() throws Exception {
    AtomicLong clock = new AtomicLong();
    Fixture fixture = new Fixture(throttle(10, 2, clock));

    Response first = fixture.send("POST", "/_login", "token=wrong-token");
    Response second = fixture.send("POST", "/_login", "token=wrong-token");
    Response third = fixture.send("POST", "/_login", "token=wrong-token");

    assertEquals(401, first.status());
    assertEquals(401, second.status());
    assertEquals(429, third.status());
    assertEquals("2", third.headers().get("Retry-After"));
    assertEquals("Too Many Requests", bodyText(third));
  }

  private static void validLoginStillSucceedsWhileThrottled() throws Exception {
    AtomicLong clock = new AtomicLong();
    Fixture fixture = new Fixture(throttle(10, 1, clock));
    assertEquals(401, fixture.send("POST", "/_login", "token=wrong-token").status());
    assertEquals(429, fixture.send("POST", "/_login", "token=wrong-token").status());

    Response response = fixture.send("POST", "/_login", "token=" + fixture.rawToken());

    assertEquals(303, response.status());
    assertTrue(response.headers().get("Set-Cookie") != null);
  }

  private static void nonLoopbackLoginMarksSessionCookieSecure() throws Exception {
    Fixture fixture = new Fixture();

    Response response =
        fixture.sendAs("10.163.139.67", "POST", "/_login", "token=" + fixture.rawToken());

    assertEquals(303, response.status());
    assertContains(response.headers().get("Set-Cookie"), "; Secure");
  }

  private static void loopbackLoginAlsoMarksSessionCookieSecure() throws Exception {
    Fixture fixture = new Fixture();

    Response response =
        fixture.sendAs("127.0.0.1", "POST", "/_login", "token=" + fixture.rawToken());

    assertEquals(303, response.status());
    assertContains(response.headers().get("Set-Cookie"), "; Secure");
  }

  private static FailedAuthThrottle throttle(
      long globalBurst, long identityBurst, AtomicLong clock) {
    return new FailedAuthThrottle(
        new TokenBucketRateLimiter((int) globalBurst, 1.0, clock::get),
        new TokenBucketRateLimiter((int) identityBurst, 0.5, clock::get));
  }

  private static void unrelatedPathDelegates() throws Exception {
    Fixture fixture = new Fixture();

    Response response = fixture.send("GET", "/_health", "");

    assertEquals(200, response.status());
    assertEquals("handled /_health", bodyText(response));
  }

  private static String sessionTokenFrom(String setCookie) {
    int start = setCookie.indexOf('=') + 1;
    int end = setCookie.indexOf(';');
    return setCookie.substring(start, end);
  }

  private static final class Fixture {
    private final GadgetToken gadgetToken = GadgetToken.generate();
    private final SessionStore sessions = new SessionStore();
    private final LoginPage page;

    Fixture() {
      this(new FailedAuthThrottle());
    }

    Fixture(FailedAuthThrottle throttle) {
      HttpServer.Handler delegate =
          request -> Response.text(200, "text/plain; charset=utf-8", "handled " + request.path());
      this.page =
          new LoginPage(
              delegate,
              candidate -> GadgetToken.verify(candidate, gadgetToken.tokenHash()),
              sessions,
              throttle);
    }

    LoginPage page() {
      return page;
    }

    String rawToken() {
      return gadgetToken.token();
    }

    SessionStore sessions() {
      return sessions;
    }

    Response send(String method, String target, String body) throws Exception {
      return sendAs("unknown", method, target, body);
    }

    Response sendAs(String remoteAddress, String method, String target, String body)
        throws Exception {
      Map<String, String> headers =
          body.isEmpty()
              ? Collections.emptyMap()
              : Map.of("Content-Type", "application/x-www-form-urlencoded");
      return page.handle(
          new Request(
              method, target, headers, body.getBytes(StandardCharsets.UTF_8), remoteAddress));
    }
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void assertContains(String text, String fragment) {
    if (!text.contains(fragment)) {
      throw new AssertionError("expected <" + text + "> to contain <" + fragment + ">");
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
