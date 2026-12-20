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
import java.util.OptionalLong;

/** JVM tests for the directory network diagram block and arrow layout. */
public final class GraphDiagramLayoutTest {
  public static void main(String[] args) {
    laysOutBlocksAndConnectionArrowsWithProtocolAndState();
    anchorsArrowsOnBlockEdgesWithDirectionAndLabel();
    mapsEveryStateToToneAndRejectsInvalidInput();
    emptyGraphProducesEmptyDiagram();
    System.out.println("PASS GraphDiagramLayoutTest");
  }

  private static void laysOutBlocksAndConnectionArrowsWithProtocolAndState() {
    GraphDiagram diagram = GraphDiagramLayout.layout(sampleGraph());

    assertEquals(6, diagram.blocks().size());
    assertEquals(6, diagram.arrows().size());
    assertTrue(diagram.hasArrows(), "diagram must report arrows");
    assertTrue(diagram.width() > 0, "diagram width must be positive");
    assertTrue(diagram.height() > diagram.width(), "vertical bands must grow the height");

    GraphBlockPlacement service = diagram.block("service:herdr").orElseThrow();
    assertEquals(GraphNodeKind.SERVICE, service.kind());
    assertEquals("herdr", service.title());
    assertEquals("service \u00b7 active", service.subtitle());
    assertEquals(GraphStateTone.LIVE, service.tone());

    GraphArrowPlacement agent = arrow(diagram, "conn:agent:laptop");
    assertEquals("wss \u00b7 connected", agent.label());
    assertEquals("wss", agent.protocol());
    assertEquals(GraphState.CONNECTED, agent.state());
    assertEquals(GraphDirection.BIDIRECTIONAL, agent.direction());
    assertEquals(GraphStateTone.LIVE, agent.tone());

    GraphArrowPlacement tunnel = arrow(diagram, "conn:tunnel:herdr:3");
    assertEquals("https \u00b7 active", tunnel.label());
    assertEquals(GraphConnectionKind.TUNNEL, tunnel.kind());
    assertEquals(GraphStateTone.LIVE, tunnel.tone());

    GraphArrowPlacement upstream = arrow(diagram, "conn:upstream:herdr");
    assertEquals("http \u00b7 idle", upstream.label());
    assertEquals(GraphStateTone.IDLE, upstream.tone());

    GraphArrowPlacement publish = arrow(diagram, "conn:publish:herdr");
    assertEquals("http \u00b7 expired", publish.label());
    assertEquals(GraphStateTone.FAILED, publish.tone());
  }

  private static void anchorsArrowsOnBlockEdgesWithDirectionAndLabel() {
    GraphDiagram diagram = GraphDiagramLayout.layout(sampleGraph());

    for (GraphArrowPlacement arrow : diagram.arrows()) {
      GraphBlockPlacement from = diagram.block(arrow.fromNodeId()).orElseThrow();
      GraphBlockPlacement to = diagram.block(arrow.toNodeId()).orElseThrow();
      assertTrue(arrow.points().size() >= 2, "arrow needs at least two points");
      DiagramPoint start = arrow.points().get(0);
      DiagramPoint end = arrow.points().get(arrow.points().size() - 1);
      assertTrue(onBlockBoundary(from, start), arrow.connectionId() + " must start on from block");
      assertTrue(onBlockBoundary(to, end), arrow.connectionId() + " must end on to block");
      for (DiagramPoint point : arrow.points()) {
        assertInsideCanvas(diagram, point);
      }
      assertTrue(arrow.labelX() >= 0 && arrow.labelX() <= diagram.width(), "label x in canvas");
      assertTrue(arrow.labelY() >= 0 && arrow.labelY() <= diagram.height(), "label y in canvas");
      assertTrue(arrow.label().contains(" \u00b7 "), "label must combine protocol and state");
    }
    GraphArrowPlacement agent = arrow(diagram, "conn:agent:laptop");
    GraphArrowPlacement resolve = arrow(diagram, "conn:resolve:herdr");
    assertEquals(GraphDirection.BIDIRECTIONAL, agent.direction());
    assertEquals(GraphDirection.FORWARD, resolve.direction());
    assertTrue(agent.points().size() % 2 == 0, "orthogonal arrows use an even number of segments");
  }

  private static void mapsEveryStateToToneAndRejectsInvalidInput() {
    assertEquals(GraphStateTone.LIVE, GraphStateTone.of(GraphState.ACTIVE));
    assertEquals(GraphStateTone.LIVE, GraphStateTone.of(GraphState.CONNECTED));
    assertEquals(GraphStateTone.IDLE, GraphStateTone.of(GraphState.IDLE));
    assertEquals(GraphStateTone.FAILED, GraphStateTone.of(GraphState.DISCONNECTED));
    assertEquals(GraphStateTone.FAILED, GraphStateTone.of(GraphState.EXPIRED));
    assertEquals(GraphStateTone.UNKNOWN, GraphStateTone.of(GraphState.UNKNOWN));
    assertEquals("live", GraphStateTone.LIVE.wireValue());

    assertThrows(IllegalArgumentException.class, () -> GraphDiagramLayout.layout(null));
    assertThrows(IllegalArgumentException.class, () -> new DiagramPoint(Float.NaN, 0f));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphArrowPlacement(
                "conn:x",
                GraphConnectionKind.AGENT,
                "gadget:a",
                "device:phone",
                "wss",
                GraphState.CONNECTED,
                GraphDirection.FORWARD,
                GraphStateTone.LIVE,
                " ",
                List.of(new DiagramPoint(0f, 0f), new DiagramPoint(1f, 1f)),
                0f,
                0f));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphArrowPlacement(
                "conn:x",
                GraphConnectionKind.AGENT,
                "gadget:a",
                "device:phone",
                "wss",
                GraphState.CONNECTED,
                GraphDirection.FORWARD,
                GraphStateTone.LIVE,
                "wss \u00b7 connected",
                List.of(new DiagramPoint(0f, 0f)),
                0f,
                0f));
  }

  private static void emptyGraphProducesEmptyDiagram() {
    GraphDiagram diagram = GraphDiagramLayout.layout(new NetworkGraph(0L, List.of(), List.of()));

    assertEquals(0, diagram.blocks().size());
    assertEquals(0, diagram.arrows().size());
    assertTrue(diagram.width() > 0, "empty diagram keeps a canvas width");
    assertTrue(diagram.height() > 0, "empty diagram keeps a canvas height");
    assertEquals(false, diagram.hasArrows());
    assertEquals(Optional.empty(), diagram.block("missing"));
    assertThrows(
        IllegalArgumentException.class, () -> new GraphDiagram(-1, 10, List.of(), List.of()));
    assertThrows(IllegalArgumentException.class, () -> new GraphDiagram(10, 10, null, List.of()));
  }

  private static NetworkGraph sampleGraph() {
    GraphNode device =
        new GraphNode("device:phone", GraphNodeKind.DEVICE, "phone directory", GraphState.ACTIVE);
    GraphNode gadget =
        new GraphNode("gadget:laptop", GraphNodeKind.GADGET, "laptop", GraphState.CONNECTED);
    GraphNode service =
        new GraphNode("service:herdr", GraphNodeKind.SERVICE, "herdr", GraphState.ACTIVE);
    GraphNode lease =
        new GraphNode(
            "lease:herdr:3",
            GraphNodeKind.LEASE,
            "generation 3",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of());
    GraphNode provider =
        new GraphNode(
            "provider:ngrok-direct", GraphNodeKind.PROVIDER, "ngrok-direct", GraphState.ACTIVE);
    GraphNode process =
        new GraphNode("process:herdr", GraphNodeKind.PROCESS, "127.0.0.1:7681", GraphState.ACTIVE);
    return new NetworkGraph(
        1_000L,
        List.of(device, gadget, service, lease, provider, process),
        List.of(
            new GraphConnection(
                "conn:agent:laptop",
                GraphConnectionKind.AGENT,
                "agent control",
                "gadget:laptop",
                "device:phone",
                "wss",
                GraphDirection.BIDIRECTIONAL,
                GraphState.CONNECTED),
            new GraphConnection(
                "conn:resolve:herdr",
                GraphConnectionKind.RESOLVE,
                "lookup",
                "device:phone",
                "service:herdr",
                "http",
                GraphDirection.FORWARD,
                GraphState.ACTIVE),
            new GraphConnection(
                "conn:lease:herdr",
                GraphConnectionKind.LEASE,
                "current endpoint lease",
                "service:herdr",
                "lease:herdr:3",
                "https",
                GraphDirection.FORWARD,
                GraphState.ACTIVE),
            new GraphConnection(
                "conn:tunnel:herdr:3",
                GraphConnectionKind.TUNNEL,
                "tunnel endpoint",
                "lease:herdr:3",
                "provider:ngrok-direct",
                "https",
                GraphDirection.FORWARD,
                GraphState.ACTIVE),
            new GraphConnection(
                "conn:upstream:herdr",
                GraphConnectionKind.UPSTREAM,
                "upstream",
                "service:herdr",
                "process:herdr",
                "http",
                GraphDirection.FORWARD,
                GraphState.IDLE),
            new GraphConnection(
                "conn:publish:herdr",
                GraphConnectionKind.PUBLISH,
                "published name",
                "gadget:laptop",
                "service:herdr",
                "http",
                GraphDirection.FORWARD,
                GraphState.EXPIRED)));
  }

  private static GraphArrowPlacement arrow(GraphDiagram diagram, String connectionId) {
    return diagram.arrows().stream()
        .filter(arrow -> arrow.connectionId().equals(connectionId))
        .findFirst()
        .orElseThrow();
  }

  private static boolean onBlockBoundary(GraphBlockPlacement block, DiagramPoint point) {
    boolean insideX = point.x() >= block.left() && point.x() <= block.right();
    boolean insideY = point.y() >= block.top() && point.y() <= block.bottom();
    boolean onEdgeX =
        Math.abs(point.x() - block.left()) < 0.01f || Math.abs(point.x() - block.right()) < 0.01f;
    boolean onEdgeY =
        Math.abs(point.y() - block.top()) < 0.01f || Math.abs(point.y() - block.bottom()) < 0.01f;
    return (insideX && onEdgeY) || (insideY && onEdgeX);
  }

  private static void assertInsideCanvas(GraphDiagram diagram, DiagramPoint point) {
    assertTrue(point.x() >= 0 && point.x() <= diagram.width(), "arrow x must stay inside canvas");
    assertTrue(point.y() >= 0 && point.y() <= diagram.height(), "arrow y must stay inside canvas");
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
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
