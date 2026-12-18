package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/** JVM test for the directory request handler. */
public final class RouterHandlerTest {
  public static void main(String[] args) throws Exception {
    healthEndpointReturnsJson();
    unknownPathReturnsNotFound();
    rotateServiceRejectsBlankAndMissingRoutes();
    System.out.println("PASS RouterHandlerTest");
  }

  private static void healthEndpointReturnsJson() throws Exception {
    RouterHandler handler = handler();
    Request request = new Request("GET", "/_health", Collections.emptyMap(), new byte[0]);

    Response response = handler.handle(request);

    assertEquals(200, response.status());
    assertEquals("application/json; charset=utf-8", response.headers().get("Content-Type"));
    assertEquals(
        "{\"ok\":true,\"version\":\"1.0\"}", new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void unknownPathReturnsNotFound() throws Exception {
    RouterHandler handler = handler();
    Request request = new Request("GET", "/missing", Collections.emptyMap(), new byte[0]);

    Response response = handler.handle(request);

    assertEquals(404, response.status());
    assertEquals("text/plain; charset=utf-8", response.headers().get("Content-Type"));
    assertEquals("Not Found", new String(response.body(), StandardCharsets.UTF_8));
  }

  private static void rotateServiceRejectsBlankAndMissingRoutes() {
    RouterHandler handler = handler();
    assertThrows(IllegalArgumentException.class, () -> handler.rotateService(" ", 1_000L, 2_000L));
    assertThrows(
        IllegalStateException.class, () -> handler.rotateService("missing", 1_000L, 2_000L));
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static RouterHandler handler() {
    SqlDatabase unusedDatabase =
        new SqlDatabase() {
          @Override
          public int execute(String sql, List<String> arguments) {
            throw new AssertionError("unexpected SQL");
          }

          @Override
          public List<SqlRow> query(String sql, List<String> arguments) {
            return List.of();
          }

          @Override
          public <T> T transaction(Supplier<T> work) {
            throw new AssertionError("unexpected SQL");
          }
        };
    return new RouterHandler(unusedDatabase);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
