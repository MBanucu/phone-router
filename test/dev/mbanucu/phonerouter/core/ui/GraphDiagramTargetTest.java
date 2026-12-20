package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphConnection;
import dev.mbanucu.phonerouter.core.graph.GraphConnectionKind;
import dev.mbanucu.phonerouter.core.graph.GraphDirection;
import dev.mbanucu.phonerouter.core.graph.GraphNode;
import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.GraphState;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.List;
import java.util.Optional;

/** JVM tests for resolving a diagram tap to a block or connection id. */
public final class GraphDiagramTargetTest {
  public static void main(String[] args) {
    resolvesBlockTapsBeforeArrowTaps();
    resolvesArrowTapsWithinSlopAndIgnoresFarTaps();
    rejectsInvalidTapInput();
    System.out.println("PASS GraphDiagramTargetTest");
  }

  private static void resolvesBlockTapsBeforeArrowTaps() {
    GraphDiagram diagram = GraphDiagramLayout.layout(sampleGraph());
    GraphBlockPlacement device = diagram.block("device:phone").orElseThrow();
    GraphBlockPlacement service = diagram.block("service:herdr").orElseThrow();

    assertEquals(
        Optional.of("device:phone"),
        diagram.targetAt(device.centerX(), device.centerY(), 12f));
    assertEquals(
        Optional.of("service:herdr"),
        diagram.targetAt(service.centerX(), service.centerY(), 12f));
    assertEquals(
        Optional.of("device:phone"),
        diagram.targetAt(device.left(), device.top(), 12f));
    assertEquals(
        Optional.of("device:phone"),
        diagram.targetAt(device.centerX(), device.bottom(), 12f));
  }

  private static void resolvesArrowTapsWithinSlopAndIgnoresFarTaps() {
    GraphDiagram diagram = GraphDiagramLayout.layout(sampleGraph());
    GraphBlockPlacement device = diagram.block("device:phone").orElseThrow();
    GraphBlockPlacement service = diagram.block("service:herdr").orElseThrow();
    float middleY = (device.bottom() + service.top()) / 2f;

    assertEquals(
        Optional.of("conn:resolve:herdr"),
        diagram.targetAt(device.centerX(), middleY, 12f));
    assertEquals(
        Optional.of("conn:resolve:herdr"),
        diagram.targetAt(device.centerX() + 10f, middleY, 12f));
    assertEquals(
        Optional.empty(), diagram.targetAt(device.centerX() + 30f, middleY, 12f));
    assertEquals(Optional.empty(), diagram.targetAt(0f, 0f, 12f));
  }

  private static void rejectsInvalidTapInput() {
    GraphDiagram diagram = GraphDiagramLayout.layout(sampleGraph());

    assertThrows(
        IllegalArgumentException.class,
        () -> diagram.targetAt(Float.NaN, 0f, 12f));
    assertThrows(
        IllegalArgumentException.class,
        () -> diagram.targetAt(0f, Float.POSITIVE_INFINITY, 12f));
    assertThrows(
        IllegalArgumentException.class,
        () -> diagram.targetAt(0f, 0f, -1f));
    assertThrows(
        IllegalArgumentException.class,
        () -> diagram.targetAt(0f, 0f, Float.NaN));
  }

  private static NetworkGraph sampleGraph() {
    GraphNode device =
        new GraphNode(
            "device:phone",
            GraphNodeKind.DEVICE,
            "phone directory",
            GraphState.ACTIVE,
            EndpointHealth.UNKNOWN,
            java.util.OptionalLong.empty(),
            List.of());
    GraphNode service =
        new GraphNode(
            "service:herdr",
            GraphNodeKind.SERVICE,
            "herdr",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            java.util.OptionalLong.of(3L),
            List.of());
    GraphConnection resolve =
        new GraphConnection(
            "conn:resolve:herdr",
            GraphConnectionKind.RESOLVE,
            "lookup",
            "device:phone",
            "service:herdr",
            "http",
            GraphDirection.FORWARD,
            GraphState.ACTIVE);
    return new NetworkGraph(1000L, List.of(device, service), List.of(resolve));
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

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
