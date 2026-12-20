package dev.mbanucu.phonerouter.core.ui;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;

/** Deterministic diagram geometry: canvas size, block rectangles and connection arrows. */
public record GraphDiagram(
    int width, int height, List<GraphBlockPlacement> blocks, List<GraphArrowPlacement> arrows) {

  public GraphDiagram {
    if (width < 0 || height < 0) {
      throw new IllegalArgumentException("diagram size must not be negative");
    }
    if (blocks == null) {
      throw new IllegalArgumentException("blocks must not be null");
    }
    if (arrows == null) {
      throw new IllegalArgumentException("arrows must not be null");
    }
    HashSet<String> blockIds = new HashSet<>();
    for (GraphBlockPlacement block : blocks) {
      if (block == null) {
        throw new IllegalArgumentException("block must not be null");
      }
      if (!blockIds.add(block.nodeId())) {
        throw new IllegalArgumentException("duplicate block id: " + block.nodeId());
      }
    }
    HashSet<String> arrowIds = new HashSet<>();
    for (GraphArrowPlacement arrow : arrows) {
      if (arrow == null) {
        throw new IllegalArgumentException("arrow must not be null");
      }
      if (!arrowIds.add(arrow.connectionId())) {
        throw new IllegalArgumentException("duplicate arrow id: " + arrow.connectionId());
      }
    }
    blocks = List.copyOf(blocks);
    arrows = List.copyOf(arrows);
  }

  public boolean hasArrows() {
    return !arrows.isEmpty();
  }

  public Optional<GraphBlockPlacement> block(String nodeId) {
    if (nodeId == null) {
      throw new IllegalArgumentException("nodeId must not be null");
    }
    for (GraphBlockPlacement block : blocks) {
      if (block.nodeId().equals(nodeId)) {
        return Optional.of(block);
      }
    }
    return Optional.empty();
  }

  /** Resolves a density-independent tap point to the first block, else arrow, within slop. */
  public Optional<String> targetAt(float x, float y, float slop) {
    if (!Float.isFinite(x) || !Float.isFinite(y)) {
      throw new IllegalArgumentException("tap point must be finite");
    }
    if (!Float.isFinite(slop) || slop < 0f) {
      throw new IllegalArgumentException("slop must be finite and non-negative");
    }
    for (GraphBlockPlacement block : blocks) {
      if (x >= block.left() && x <= block.right() && y >= block.top() && y <= block.bottom()) {
        return Optional.of(block.nodeId());
      }
    }
    for (GraphArrowPlacement arrow : arrows) {
      if (withinSlop(arrow, x, y, slop)) {
        return Optional.of(arrow.connectionId());
      }
    }
    return Optional.empty();
  }

  private static boolean withinSlop(
      GraphArrowPlacement arrow, double x, double y, double slop) {
    List<DiagramPoint> points = arrow.points();
    for (int index = 1; index < points.size(); index++) {
      if (distanceToSegment(x, y, points.get(index - 1), points.get(index)) <= slop) {
        return true;
      }
    }
    return false;
  }

  private static double distanceToSegment(
      double x, double y, DiagramPoint start, DiagramPoint end) {
    double dx = end.x() - start.x();
    double dy = end.y() - start.y();
    double lengthSquared = dx * dx + dy * dy;
    if (lengthSquared == 0.0) {
      return Math.hypot(x - start.x(), y - start.y());
    }
    double fraction = ((x - start.x()) * dx + (y - start.y()) * dy) / lengthSquared;
    double clamped = Math.max(0.0, Math.min(1.0, fraction));
    double closestX = start.x() + clamped * dx;
    double closestY = start.y() + clamped * dy;
    return Math.hypot(x - closestX, y - closestY);
  }
}
