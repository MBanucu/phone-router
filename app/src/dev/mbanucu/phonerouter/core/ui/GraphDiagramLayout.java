package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphConnection;
import dev.mbanucu.phonerouter.core.graph.GraphNode;
import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Places graph blocks in vertical kind bands and routes connection arrows between block edges. */
public final class GraphDiagramLayout {
  static final float BLOCK_WIDTH = 132f;
  static final float BLOCK_HEIGHT = 54f;
  static final float COLUMN_GAP = 16f;
  static final float ROW_GAP = 50f;
  static final float CANVAS_PADDING = 8f;
  static final int MAX_COLUMNS = 2;
  private static final float EPSILON = 0.01f;
  private static final String SEPARATOR = " \u00b7 ";
  private static final List<GraphNodeKind> BAND_ORDER =
      List.of(
          GraphNodeKind.DEVICE,
          GraphNodeKind.GADGET,
          GraphNodeKind.ROUTE,
          GraphNodeKind.SERVICE,
          GraphNodeKind.LEASE,
          GraphNodeKind.PROVIDER,
          GraphNodeKind.PROCESS);

  private GraphDiagramLayout() {}

  public static GraphDiagram layout(NetworkGraph graph) {
    if (graph == null) {
      throw new IllegalArgumentException("graph must not be null");
    }
    int width = canvasWidth();
    Map<String, GraphBlockPlacement> blocksById = new LinkedHashMap<>();
    List<GraphBlockPlacement> blocks = placeBlocks(graph, width, blocksById);
    int height = canvasHeight(blocks);
    List<GraphArrowPlacement> arrows = placeArrows(graph, blocksById, width, height);
    return new GraphDiagram(width, height, blocks, arrows);
  }

  private static int canvasWidth() {
    return Math.round(
        CANVAS_PADDING * 2f + MAX_COLUMNS * BLOCK_WIDTH + (MAX_COLUMNS - 1) * COLUMN_GAP);
  }

  private static List<GraphBlockPlacement> placeBlocks(
      NetworkGraph graph, int width, Map<String, GraphBlockPlacement> byId) {
    List<GraphBlockPlacement> blocks = new ArrayList<>();
    float cursorY = CANVAS_PADDING;
    for (GraphNodeKind kind : BAND_ORDER) {
      List<GraphNode> band = nodesOfKind(graph, kind);
      if (band.isEmpty()) {
        continue;
      }
      int rows = (band.size() + MAX_COLUMNS - 1) / MAX_COLUMNS;
      for (int row = 0; row < rows; row++) {
        int start = row * MAX_COLUMNS;
        int count = Math.min(MAX_COLUMNS, band.size() - start);
        float top = cursorY + row * (BLOCK_HEIGHT + ROW_GAP);
        for (int column = 0; column < count; column++) {
          GraphNode node = band.get(start + column);
          float left = columnLeft(column, count, width);
          GraphBlockPlacement block = blockPlacement(node, left, top);
          byId.put(node.id(), block);
          blocks.add(block);
        }
      }
      cursorY += rows * (BLOCK_HEIGHT + ROW_GAP);
    }
    return blocks;
  }

  private static List<GraphNode> nodesOfKind(NetworkGraph graph, GraphNodeKind kind) {
    List<GraphNode> nodes = new ArrayList<>();
    for (GraphNode node : graph.nodes()) {
      if (node.kind() == kind) {
        nodes.add(node);
      }
    }
    return nodes;
  }

  private static float columnLeft(int column, int count, int width) {
    if (count == 1) {
      return (width - BLOCK_WIDTH) / 2f;
    }
    return CANVAS_PADDING + column * (BLOCK_WIDTH + COLUMN_GAP);
  }

  private static GraphBlockPlacement blockPlacement(GraphNode node, float left, float top) {
    return new GraphBlockPlacement(
        node.id(),
        node.kind(),
        node.label(),
        node.kind().wireValue() + SEPARATOR + node.state().wireValue(),
        node.state(),
        GraphStateTone.of(node.state()),
        left,
        top,
        BLOCK_WIDTH,
        BLOCK_HEIGHT);
  }

  private static int canvasHeight(List<GraphBlockPlacement> blocks) {
    if (blocks.isEmpty()) {
      return Math.round(CANVAS_PADDING * 2f);
    }
    float bottom = 0f;
    for (GraphBlockPlacement block : blocks) {
      bottom = Math.max(bottom, block.bottom());
    }
    return Math.round(bottom + CANVAS_PADDING);
  }

  private static List<GraphArrowPlacement> placeArrows(
      NetworkGraph graph, Map<String, GraphBlockPlacement> blocksById, int width, int height) {
    List<GraphArrowPlacement> arrows = new ArrayList<>();
    for (GraphConnection connection : graph.connections()) {
      GraphBlockPlacement from = blocksById.get(connection.from());
      GraphBlockPlacement to = blocksById.get(connection.to());
      if (from == null || to == null) {
        throw new IllegalArgumentException(
            "connection " + connection.id() + " references a missing block");
      }
      List<DiagramPoint> points = route(from, to);
      DiagramPoint label = labelPosition(points);
      arrows.add(
          new GraphArrowPlacement(
              connection.id(),
              connection.kind(),
              connection.from(),
              connection.to(),
              connection.protocol(),
              connection.state(),
              connection.direction(),
              GraphStateTone.of(connection.state()),
              connection.protocol() + SEPARATOR + connection.state().wireValue(),
              points,
              clamp(label.x(), width),
              clamp(label.y(), height)));
    }
    return arrows;
  }

  private static List<DiagramPoint> route(GraphBlockPlacement from, GraphBlockPlacement to) {
    if (to.top() >= from.bottom()) {
      return verticalRoute(from.centerX(), from.bottom(), to.centerX(), to.top());
    }
    if (from.top() >= to.bottom()) {
      return verticalRoute(from.centerX(), from.top(), to.centerX(), to.bottom());
    }
    return horizontalRoute(from, to);
  }

  private static List<DiagramPoint> verticalRoute(
      float startX, float startY, float endX, float endY) {
    if (Math.abs(startX - endX) < EPSILON) {
      return List.of(new DiagramPoint(startX, startY), new DiagramPoint(endX, endY));
    }
    float middleY = (startY + endY) / 2f;
    return List.of(
        new DiagramPoint(startX, startY),
        new DiagramPoint(startX, middleY),
        new DiagramPoint(endX, middleY),
        new DiagramPoint(endX, endY));
  }

  private static List<DiagramPoint> horizontalRoute(
      GraphBlockPlacement from, GraphBlockPlacement to) {
    if (to.left() >= from.right()) {
      return List.of(
          new DiagramPoint(from.right(), from.centerY()),
          new DiagramPoint(to.left(), to.centerY()));
    }
    if (from.left() >= to.right()) {
      return List.of(
          new DiagramPoint(from.left(), from.centerY()),
          new DiagramPoint(to.right(), to.centerY()));
    }
    return verticalRoute(from.centerX(), from.bottom(), to.centerX(), to.top());
  }

  private static DiagramPoint labelPosition(List<DiagramPoint> points) {
    if (points.size() == 4) {
      return midpoint(points.get(1), points.get(2));
    }
    return midpoint(points.get(0), points.get(points.size() - 1));
  }

  private static DiagramPoint midpoint(DiagramPoint first, DiagramPoint second) {
    return new DiagramPoint((first.x() + second.x()) / 2f, (first.y() + second.y()) / 2f);
  }

  private static float clamp(float value, float maximum) {
    return Math.max(0f, Math.min(maximum, value));
  }
}
