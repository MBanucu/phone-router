package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** JVM tests for the read-only directory graph HTTP endpoint. */
public final class GraphEndpointTest {
  public static void main(String[] args) {
    servesGraphJsonForGet();
    rejectsOtherMethodsAndPaths();
    System.out.println("PASS GraphEndpointTest");
  }

  private static void servesGraphJsonForGet() {
    NetworkGraph graph =
        new NetworkGraph(
            1_500L,
            List.of(
                new GraphNode(
                    "device:phone",
                    GraphNodeKind.DEVICE,
                    "phone directory",
                    GraphState.ACTIVE)),
            List.of());
    GraphEndpoint endpoint = new GraphEndpoint(() -> graph);

    Response response = endpoint.handle(request("GET", "/_admin/graph"));

    assertEquals(200, response.status());
    assertEquals("application/json; charset=utf-8", response.headers().get("Content-Type"));
    JsonObject body = JsonObject.parse(new String(response.body(), StandardCharsets.UTF_8));
    assertEquals(1_500L, body.requireLong("generatedAt"));
    assertEquals(1, body.requireObjectList("nodes").size());
    assertEquals(0, body.requireObjectList("connections").size());
    assertThrows(
        IllegalArgumentException.class, () -> new GraphEndpoint(null));
  }

  private static void rejectsOtherMethodsAndPaths() {
    GraphEndpoint endpoint = new GraphEndpoint(() -> new NetworkGraph(0L, List.of(), List.of()));

    Response wrongMethod = endpoint.handle(request("POST", "/_admin/graph"));
    assertEquals(405, wrongMethod.status());
    assertEquals("GET", wrongMethod.headers().get("Allow"));
    Response wrongPath = endpoint.handle(request("GET", "/_admin/other"));
    assertEquals(404, wrongPath.status());
  }

  private static Request request(String method, String target) {
    return new Request(method, target, Map.of(), new byte[0]);
  }

  private static void assertThrows(Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but got " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
