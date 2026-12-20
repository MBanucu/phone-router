package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphAttribute;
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

/** JVM tests for the Android-free directory graph canvas model and layout. */
public final class GraphCanvasViewModelTest {
  private static final String SEPARATOR = " \u00b7 ";

  public static void main(String[] args) {
    buildsSectionsAndServiceBlocksInKindOrder();
    summarizesSshdProcessBlockWithAddress();
    mapsStateAndHealthToTones();
    summarizesCountsAndEmptyState();
    computesTwoColumnLayoutWithinWidthWithoutOverlap();
    computesSingleColumnLayoutForNarrowWidth();
    emptyModelHasZeroHeightLayout();
    rejectsInvalidInputs();
    System.out.println("PASS GraphCanvasViewModelTest");
  }

  private static void buildsSectionsAndServiceBlocksInKindOrder() {
    NetworkGraph graph = sampleGraph();
    GraphCanvasViewModel viewModel = new GraphCanvasViewModel();

    GraphCanvasModel model = viewModel.view(graph);

    assertEquals("Directory network", model.headline());
    assertEquals(
        "6 blocks" + SEPARATOR + "2 services" + SEPARATOR + "2 connections", model.summary());
    assertEquals(false, model.empty());
    assertEquals(6, model.blockCount());
    assertEquals(2, model.serviceCount());
    assertEquals(5, model.sections().size());
    assertEquals("Devices", model.sections().get(0).label());
    assertEquals("Gadgets", model.sections().get(1).label());
    assertEquals("Services", model.sections().get(2).label());
    assertEquals("Routes", model.sections().get(3).label());
    assertEquals("Leases", model.sections().get(4).label());
    GraphBlock device = model.sections().get(0).blocks().get(0);
    assertEquals("device:phone", device.id());
    assertEquals("Device", device.kindLabel());
    assertEquals("active" + SEPARATOR + "directory", device.detail());
    GraphBlock gadget = model.sections().get(1).blocks().get(0);
    assertEquals("connected" + SEPARATOR + "nixos", gadget.detail());
    GraphBlock herdr = serviceBlock(model, "service:herdr");
    assertEquals(GraphNodeKind.SERVICE, herdr.kind());
    assertEquals("herdr", herdr.label());
    assertEquals("Service", herdr.kindLabel());
    assertEquals(GraphState.ACTIVE, herdr.state());
    assertEquals(EndpointHealth.HEALTHY, herdr.health());
    assertEquals(OptionalLong.of(3L), herdr.generation());
    assertEquals("/herdr", herdr.summary());
    assertEquals(
        "active" + SEPARATOR + "healthy" + SEPARATOR + "gen 3" + SEPARATOR + "/herdr",
        herdr.detail());
    assertEquals(GraphCanvasTone.OK, herdr.tone());
    GraphBlock published = serviceBlock(model, "service:site.dir");
    assertEquals("127.0.0.1:8080", published.summary());
    assertEquals(GraphCanvasTone.MUTED, published.tone());
  }

  private static void summarizesSshdProcessBlockWithAddress() {
    GraphNode sshd =
        new GraphNode(
            "process:ssh.dir",
            GraphNodeKind.PROCESS,
            "sshd",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(2L),
            List.of(
                new GraphAttribute("address", "127.0.0.1:8022"),
                new GraphAttribute("managed", "false")));
    GraphCanvasModel model =
        new GraphCanvasViewModel().view(new NetworkGraph(1_000L, List.of(sshd), List.of()));

    GraphBlock block = model.sections().get(0).blocks().get(0);
    assertEquals("127.0.0.1:8022", block.summary());
    assertEquals(
        "active" + SEPARATOR + "healthy" + SEPARATOR + "gen 2" + SEPARATOR + "127.0.0.1:8022",
        block.detail());
  }

  private static void mapsStateAndHealthToTones() {
    assertEquals(GraphCanvasTone.OK, block(GraphState.ACTIVE, EndpointHealth.HEALTHY).tone());
    assertEquals(GraphCanvasTone.OK, block(GraphState.CONNECTED, EndpointHealth.UNKNOWN).tone());
    assertEquals(GraphCanvasTone.OK, block(GraphState.IDLE, EndpointHealth.HEALTHY).tone());
    assertEquals(
        GraphCanvasTone.CRITICAL, block(GraphState.ACTIVE, EndpointHealth.UNHEALTHY).tone());
    assertEquals(
        GraphCanvasTone.CRITICAL, block(GraphState.EXPIRED, EndpointHealth.HEALTHY).tone());
    assertEquals(
        GraphCanvasTone.WARNING, block(GraphState.DISCONNECTED, EndpointHealth.UNKNOWN).tone());
    assertEquals(GraphCanvasTone.MUTED, block(GraphState.IDLE, EndpointHealth.UNKNOWN).tone());
    assertEquals(GraphCanvasTone.MUTED, block(GraphState.UNKNOWN, EndpointHealth.UNKNOWN).tone());
  }

  private static void summarizesCountsAndEmptyState() {
    GraphCanvasViewModel viewModel = new GraphCanvasViewModel();

    GraphCanvasModel empty = viewModel.view(NetworkGraph.empty());

    assertEquals(true, empty.empty());
    assertEquals(0, empty.blockCount());
    assertEquals(0, empty.serviceCount());
    assertEquals(
        "0 blocks" + SEPARATOR + "0 services" + SEPARATOR + "0 connections", empty.summary());
    assertEquals("Start the directory to show network blocks", empty.emptyText());
    assertEquals(0, empty.sections().size());
  }

  private static void computesTwoColumnLayoutWithinWidthWithoutOverlap() {
    GraphCanvasModel model = layoutModel();
    GraphCanvasLayout layout = GraphCanvasLayout.compute(model, 360, 1f);

    assertEquals(316, layout.height());
    assertEquals(3, layout.headers().size());
    assertEquals(4, layout.blocks().size());
    GraphSectionHeader deviceHeader = layout.headers().get(0);
    assertEquals("Devices", deviceHeader.label());
    assertEquals(0, deviceHeader.x());
    assertEquals(0, deviceHeader.y());
    assertEquals(360, deviceHeader.width());
    assertEquals(24, deviceHeader.height());
    GraphCanvasBlockPlacement device = layout.blocks().get(0);
    assertEquals("device:phone", device.block().id());
    assertEquals(0, device.x());
    assertEquals(28, device.y());
    assertEquals(175, device.width());
    assertEquals(72, device.height());
    GraphCanvasBlockPlacement gadget = layout.blocks().get(1);
    assertEquals(0, gadget.x());
    assertEquals(136, gadget.y());
    GraphCanvasBlockPlacement herdr = layout.blocks().get(2);
    assertEquals(0, herdr.x());
    assertEquals(244, herdr.y());
    GraphCanvasBlockPlacement published = layout.blocks().get(3);
    assertEquals(185, published.x());
    assertEquals(244, published.y());
    for (GraphCanvasBlockPlacement placement : layout.blocks()) {
      assertEquals(true, placement.x() >= 0);
      assertEquals(true, placement.right() <= 360);
      assertEquals(true, placement.bottom() <= layout.height());
    }
    for (int first = 0; first < layout.blocks().size(); first++) {
      for (int second = first + 1; second < layout.blocks().size(); second++) {
        assertEquals(false, overlaps(layout.blocks().get(first), layout.blocks().get(second)));
      }
    }
    for (GraphSectionHeader header : layout.headers()) {
      for (GraphCanvasBlockPlacement placement : layout.blocks()) {
        assertEquals(false, overlaps(header, placement));
      }
    }
    assertEquals(layout, GraphCanvasLayout.compute(model, 360, 1f));
  }

  private static void computesSingleColumnLayoutForNarrowWidth() {
    GraphCanvasModel model = twoServiceModel();
    GraphCanvasLayout layout = GraphCanvasLayout.compute(model, 120, 1f);

    assertEquals(1, layout.headers().size());
    assertEquals(2, layout.blocks().size());
    assertEquals(120, layout.headers().get(0).width());
    assertEquals(120, layout.blocks().get(0).width());
    assertEquals(0, layout.blocks().get(0).x());
    assertEquals(28, layout.blocks().get(0).y());
    assertEquals(0, layout.blocks().get(1).x());
    assertEquals(110, layout.blocks().get(1).y());
    assertEquals(182, layout.height());
  }

  private static void emptyModelHasZeroHeightLayout() {
    GraphCanvasModel empty = new GraphCanvasViewModel().view(NetworkGraph.empty());

    GraphCanvasLayout layout = GraphCanvasLayout.compute(empty, 360, 1f);

    assertEquals(0, layout.height());
    assertEquals(0, layout.headers().size());
    assertEquals(0, layout.blocks().size());
  }

  private static void rejectsInvalidInputs() {
    GraphCanvasViewModel viewModel = new GraphCanvasViewModel();
    assertThrows(NullPointerException.class, () -> viewModel.view(null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphBlock(
                " ",
                GraphNodeKind.SERVICE,
                "herdr",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphBlock(
                "service:herdr",
                GraphNodeKind.SERVICE,
                " ",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                ""));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphBlock(
                "service:herdr",
                GraphNodeKind.SERVICE,
                "herdr",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.of(-1L),
                ""));
    assertThrows(
        NullPointerException.class,
        () ->
            new GraphBlock(
                "service:herdr",
                GraphNodeKind.SERVICE,
                "herdr",
                GraphState.ACTIVE,
                EndpointHealth.UNKNOWN,
                OptionalLong.empty(),
                null));
    GraphCanvasModel model = layoutModel();
    assertThrows(NullPointerException.class, () -> GraphCanvasLayout.compute(null, 360, 1f));
    assertThrows(IllegalArgumentException.class, () -> GraphCanvasLayout.compute(model, 0, 1f));
    assertThrows(IllegalArgumentException.class, () -> GraphCanvasLayout.compute(model, 360, 0f));
    assertThrows(
        IllegalArgumentException.class, () -> GraphCanvasLayout.compute(model, 360, Float.NaN));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new GraphCanvasSection(
                GraphNodeKind.SERVICE,
                " ",
                List.of(block(GraphState.ACTIVE, EndpointHealth.UNKNOWN))));
    assertThrows(
        IllegalArgumentException.class,
        () -> new GraphCanvasSection(GraphNodeKind.SERVICE, "Services", List.of()));
  }

  private static NetworkGraph sampleGraph() {
    GraphNode device =
        new GraphNode(
            "device:phone",
            GraphNodeKind.DEVICE,
            "phone directory",
            GraphState.ACTIVE,
            EndpointHealth.UNKNOWN,
            OptionalLong.empty(),
            List.of(new GraphAttribute("role", "directory")));
    GraphNode gadget =
        new GraphNode(
            "gadget:nixos-laptop",
            GraphNodeKind.GADGET,
            "nixos-laptop",
            GraphState.CONNECTED,
            EndpointHealth.UNKNOWN,
            OptionalLong.empty(),
            List.of(new GraphAttribute("host", "nixos")));
    GraphNode herdr =
        new GraphNode(
            "service:herdr",
            GraphNodeKind.SERVICE,
            "herdr",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of(
                new GraphAttribute("publicPath", "/herdr"),
                new GraphAttribute("upstream", "http://127.0.0.1:7684"),
                new GraphAttribute("protocol", "http-api")));
    GraphNode site =
        new GraphNode(
            "service:site.dir",
            GraphNodeKind.SERVICE,
            "site.dir",
            GraphState.IDLE,
            EndpointHealth.UNKNOWN,
            OptionalLong.empty(),
            List.of(new GraphAttribute("origin", "127.0.0.1:8080")));
    GraphNode route =
        new GraphNode(
            "route:herdr",
            GraphNodeKind.ROUTE,
            "herdr",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of(new GraphAttribute("publicPath", "/herdr")));
    GraphNode lease =
        new GraphNode(
            "lease:herdr:3",
            GraphNodeKind.LEASE,
            "generation 3",
            GraphState.ACTIVE,
            EndpointHealth.HEALTHY,
            OptionalLong.of(3L),
            List.of(new GraphAttribute("endpoint", "https://x.ngrok.app")));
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
    GraphConnection routeEdge =
        new GraphConnection(
            "conn:route:herdr",
            GraphConnectionKind.ROUTE,
            "public route",
            "route:herdr",
            "service:herdr",
            "http",
            GraphDirection.FORWARD,
            GraphState.ACTIVE);
    return new NetworkGraph(
        1_000L, List.of(device, gadget, herdr, site, route, lease), List.of(resolve, routeEdge));
  }

  private static GraphCanvasModel layoutModel() {
    GraphCanvasSection devices =
        new GraphCanvasSection(
            GraphNodeKind.DEVICE,
            "Devices",
            List.of(
                new GraphBlock(
                    "device:phone",
                    GraphNodeKind.DEVICE,
                    "phone directory",
                    GraphState.ACTIVE,
                    EndpointHealth.UNKNOWN,
                    OptionalLong.empty(),
                    "directory")));
    GraphCanvasSection gadgets =
        new GraphCanvasSection(
            GraphNodeKind.GADGET,
            "Gadgets",
            List.of(
                new GraphBlock(
                    "gadget:nixos-laptop",
                    GraphNodeKind.GADGET,
                    "nixos-laptop",
                    GraphState.CONNECTED,
                    EndpointHealth.UNKNOWN,
                    OptionalLong.empty(),
                    "nixos")));
    GraphCanvasSection services =
        new GraphCanvasSection(
            GraphNodeKind.SERVICE,
            "Services",
            List.of(
                new GraphBlock(
                    "service:herdr",
                    GraphNodeKind.SERVICE,
                    "herdr",
                    GraphState.ACTIVE,
                    EndpointHealth.HEALTHY,
                    OptionalLong.of(3L),
                    "/herdr"),
                new GraphBlock(
                    "service:site.dir",
                    GraphNodeKind.SERVICE,
                    "site.dir",
                    GraphState.IDLE,
                    EndpointHealth.UNKNOWN,
                    OptionalLong.empty(),
                    "127.0.0.1:8080")));
    return new GraphCanvasModel(
        "Directory network",
        "4 blocks" + SEPARATOR + "2 services" + SEPARATOR + "0 connections",
        "Start the directory to show network blocks",
        List.of(devices, gadgets, services));
  }

  private static GraphCanvasModel twoServiceModel() {
    return new GraphCanvasModel(
        "Directory network",
        "2 blocks" + SEPARATOR + "2 services" + SEPARATOR + "0 connections",
        "Start the directory to show network blocks",
        List.of(
            new GraphCanvasSection(
                GraphNodeKind.SERVICE,
                "Services",
                List.of(
                    new GraphBlock(
                        "service:a",
                        GraphNodeKind.SERVICE,
                        "a",
                        GraphState.ACTIVE,
                        EndpointHealth.HEALTHY,
                        OptionalLong.empty(),
                        "/a"),
                    new GraphBlock(
                        "service:b",
                        GraphNodeKind.SERVICE,
                        "b",
                        GraphState.ACTIVE,
                        EndpointHealth.HEALTHY,
                        OptionalLong.empty(),
                        "/b")))));
  }

  private static GraphBlock block(GraphState state, EndpointHealth health) {
    return new GraphBlock(
        "service:herdr",
        GraphNodeKind.SERVICE,
        "herdr",
        state,
        health,
        OptionalLong.empty(),
        "/herdr");
  }

  private static GraphBlock serviceBlock(GraphCanvasModel model, String id) {
    for (GraphCanvasSection section : model.sections()) {
      for (GraphBlock block : section.blocks()) {
        if (block.id().equals(id)) {
          return block;
        }
      }
    }
    throw new AssertionError("missing service block: " + id);
  }

  private static boolean overlaps(GraphSectionHeader header, GraphCanvasBlockPlacement block) {
    return overlaps(
        header.x(),
        header.y(),
        header.width(),
        header.height(),
        block.x(),
        block.y(),
        block.width(),
        block.height());
  }

  private static boolean overlaps(
      GraphCanvasBlockPlacement first, GraphCanvasBlockPlacement second) {
    return overlaps(
        first.x(),
        first.y(),
        first.width(),
        first.height(),
        second.x(),
        second.y(),
        second.width(),
        second.height());
  }

  private static boolean overlaps(int ax, int ay, int aw, int ah, int bx, int by, int bw, int bh) {
    return ax < bx + bw && bx < ax + aw && ay < by + bh && by < ay + ah;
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
