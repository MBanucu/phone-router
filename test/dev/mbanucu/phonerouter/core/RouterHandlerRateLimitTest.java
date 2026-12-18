package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** JVM tests for per-IP rate limiting of directory and redirect requests. */
public final class RouterHandlerRateLimitTest {
  public static void main(String[] args) throws Exception {
    burstFromSameAddressReturnsTooManyRequests();
    separateAddressesHaveSeparateBuckets();
    internalEndpointsAreNotRateLimited();
    System.out.println("PASS RouterHandlerRateLimitTest");
  }

  private static void burstFromSameAddressReturnsTooManyRequests() throws Exception {
    RouterHandler handler = handler();

    assertNotLimited(handler.handle(request("GET", "/herdr", "10.0.0.1")));
    assertNotLimited(handler.handle(request("GET", "/_resolve/herdr", "10.0.0.1")));
    Response limited = handler.handle(request("GET", "/herdr", "10.0.0.1"));

    assertEquals(429, limited.status());
    assertEquals("text/plain; charset=utf-8", limited.headers().get("Content-Type"));
    assertEquals("1", limited.headers().get("Retry-After"));
    assertEquals("Too Many Requests", bodyText(limited));
  }

  private static void separateAddressesHaveSeparateBuckets() throws Exception {
    RouterHandler handler = handler();
    handler.handle(request("GET", "/herdr", "10.0.0.1"));
    handler.handle(request("GET", "/herdr", "10.0.0.1"));

    assertNotLimited(handler.handle(request("GET", "/herdr", "10.0.0.2")));
  }

  private static void internalEndpointsAreNotRateLimited() throws Exception {
    RouterHandler handler = handler();

    for (int i = 0; i < 5; i++) {
      assertEquals(200, handler.handle(request("GET", "/_health", "10.0.0.1")).status());
      assertNotLimited(handler.handle(request("GET", "/_admin/unknown", "10.0.0.1")));
    }
  }

  private static RouterHandler handler() {
    AtomicLong clock = new AtomicLong();
    TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(2, 1.0, clock::get);
    return new RouterHandler(new SqliteRouteDao(unusedDatabase()), limiter);
  }

  private static SqlDatabase unusedDatabase() {
    return new SqlDatabase() {
      @Override
      public int execute(String sql, List<String> arguments) {
        throw new AssertionError("unexpected SQL");
      }

      @Override
      public List<SqlRow> query(String sql, List<String> arguments) {
        throw new AssertionError("unexpected SQL");
      }

      @Override
      public <T> T transaction(Supplier<T> work) {
        throw new AssertionError("unexpected SQL");
      }
    };
  }

  private static Request request(String method, String target, String remoteAddress) {
    Map<String, String> headers = Collections.emptyMap();
    return new Request(method, target, headers, new byte[0], remoteAddress);
  }

  private static void assertNotLimited(Response response) {
    if (response.status() == 429) {
      throw new AssertionError("expected request not to be rate limited");
    }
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
