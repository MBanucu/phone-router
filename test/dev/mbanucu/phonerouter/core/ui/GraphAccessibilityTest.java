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
import java.util.OptionalLong;

/** JVM tests for the screen-reader descriptions of the graph diagram and detail pages. */
public final class GraphAccessibilityTest {
  public static void main(String[] args) {
    describesDiagramBlocksAndConnectionsInWords();
    listsAccessibleEntriesForEveryBlockAndConnection();
    describesDetailPagesAndRelatedLinks();
    emptyGraphHasAnEmptyDescriptionAndNoEntries();
    rejectsNullAndInvalidEntries();
    System.out.println("PASS GraphAccessibilityTest");
  }

  private static void describesDiagramBlocksAndConnectionsInWords() {
    String description = GraphAccessibility.diagramDescription(sampleGraph());

    assertEquals(
        "Network diagram: 2 blocks, 2 connections. "
            + "Blocks: Device phone directory, state active; "
            + "Service herdr, state active, health healthy, generation 3. "
            + "Connections: Connection \u00b7 resolve lookup from phone directory to herdr, "
            + "protocol http, forward, state active; "
            + "Connection \u00b7 tunnel tunnel endpoint from herdr to phone directory, "
            + "protocol https, bidirectional, state expired, health unhealthy, generation 3.",
        description);
  }

  private static void listsAccessibleEntriesForEveryBlockAndConnection() {
    List<GraphAccessibleEntry> entries = GraphAccessibility.entries(sampleGraph());

    assertEquals(4, entries.size());

    GraphAccessibleEntry device = entries.get(0);
    assertEquals("device:phone", device.targetId());
    assertEquals(GraphDetailTargetType.NODE, device.targetType());
    assertEquals("Device", device.typeLabel());
    assertEquals("phone directory", device.title());
    assertEquals("active", device.subtitle());
    assertEquals("Device phone directory, state active", device.description());

    GraphAccessibleEntry service = entries.get(1);
    assertEquals("service:herdr", service.targetId());
    assertEquals(GraphDetailTargetType.NODE, service.targetType());
    assertEquals("Service", service.typeLabel());
    assertEquals("herdr", service.title());
    assertEquals("active \u00b7 healthy \u00b7 gen 3", service.subtitle());
    assertEquals(
        "Service herdr, state active, health healthy, generation 3", service.description());

    GraphAccessibleEntry resolve = entries.get(2);
    assertEquals("conn:resolve:herdr", resolve.targetId());
    assertEquals(GraphDetailTargetType.CONNECTION, resolve.targetType());
    assertEquals("Connection \u00b7 resolve", resolve.typeLabel());
    assertEquals("lookup", resolve.title());
    assertEquals("phone directory \u2192 herdr \u00b7 http \u00b7 active", resolve.subtitle());
    assertEquals(
        "Connection \u00b7 resolve lookup from phone directory to herdr, "
            + "protocol http, forward, state active",
        resolve.description());

    GraphAccessibleEntry tunnel = entries.get(3);
    assertEquals("conn:tunnel:herdr", tunnel.targetId());
    assertEquals("Connection \u00b7 tunnel", tunnel.typeLabel());
    assertEquals("herdr \u2194 phone directory \u00b7 https \u00b7 expired", tunnel.subtitle());
    assertEquals(
        "Connection \u00b7 tunnel tunnel endpoint from herdr to phone directory, "
            + "protocol https, bidirectional, state expired, health unhealthy, generation 3",
        tunnel.description());
  }

  private static void describesDetailPagesAndRelatedLinks() {
    GraphDetailPage page =
        new GraphDetailViewModel().detail(sampleGraph(), "service:herdr").orElseThrow();

    assertEquals(
        "Detail for Service herdr, active, healthy, gen 3",
        GraphAccessibility.detailDescription(page));
    GraphDetailLink link = page.links().get(0);
    assertEquals(
        "Open Connection \u00b7 resolve lookup, phone directory \u2192 herdr, http, active",
        GraphAccessibility.linkDescription(link));
  }

  private static void emptyGraphHasAnEmptyDescriptionAndNoEntries() {
    NetworkGraph empty = new NetworkGraph(0L, List.of(), List.of());

    assertEquals(
        "Network diagram: 0 blocks, 0 connections.", GraphAccessibility.diagramDescription(empty));
    assertEquals(0, GraphAccessibility.entries(empty).size());
  }

  private static void rejectsNullAndInvalidEntries() {
    assertThrows(NullPointerException.class, () -> GraphAccessibility.diagramDescription(null));
    assertThrows(NullPointerException.class, () -> GraphAccessibility.entries(null));
    assertThrows(NullPointerException.class, () -> GraphAccessibility.detailDescription(null));
    assertThrows(NullPointerException.class, () -> GraphAccessibility.linkDescription(null));
    assertThrows(
        NullPointerException.class,
        () ->
            new GraphAccessibleEntry(
                null, GraphDetailTargetType.NODE, "Device", "phone", "active", "Device phone"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphAccessibleEntry(
                "device:phone", GraphDetailTargetType.NODE, "Device", "phone", "active", " "));
  }

  private static NetworkGraph sampleGraph() {
    GraphNode device =
        new GraphNode("device:phone", GraphNodeKind.DEVICE, "phone directory", GraphState.ACTIVE);
    GraphNode service =
        new GraphNode(
            "service:herdr",
            GraphNodeKind.SERVICE,
            "herdr",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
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
    GraphConnection tunnel =
        new GraphConnection(
            "conn:tunnel:herdr",
            GraphConnectionKind.TUNNEL,
            "tunnel endpoint",
            "service:herdr",
            "device:phone",
            "https",
            GraphDirection.BIDIRECTIONAL,
            GraphState.EXPIRED,
            EndpointHealth.UNHEALTHY,
            OptionalLong.of(3L),
            List.of(),
            java.util.Optional.empty());
    return new NetworkGraph(1_000L, List.of(device, service), List.of(resolve, tunnel));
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
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
