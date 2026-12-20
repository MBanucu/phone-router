package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphConnectionKind;
import dev.mbanucu.phonerouter.core.graph.GraphDirection;
import dev.mbanucu.phonerouter.core.graph.GraphState;
import java.util.List;

/** One connection arrow path with its protocol, state, direction and protocol-state label. */
public record GraphArrowPlacement(
    String connectionId,
    GraphConnectionKind kind,
    String fromNodeId,
    String toNodeId,
    String protocol,
    GraphState state,
    GraphDirection direction,
    GraphStateTone tone,
    String label,
    List<DiagramPoint> points,
    float labelX,
    float labelY) {

  public GraphArrowPlacement {
    if (connectionId == null || connectionId.isBlank()) {
      throw new IllegalArgumentException("connectionId must not be blank");
    }
    if (kind == null) {
      throw new IllegalArgumentException("kind must not be null");
    }
    if (fromNodeId == null || fromNodeId.isBlank()) {
      throw new IllegalArgumentException("fromNodeId must not be blank");
    }
    if (toNodeId == null || toNodeId.isBlank()) {
      throw new IllegalArgumentException("toNodeId must not be blank");
    }
    if (protocol == null || protocol.isBlank()) {
      throw new IllegalArgumentException("protocol must not be blank");
    }
    if (state == null) {
      throw new IllegalArgumentException("state must not be null");
    }
    if (direction == null) {
      throw new IllegalArgumentException("direction must not be null");
    }
    if (tone == null) {
      throw new IllegalArgumentException("tone must not be null");
    }
    if (label == null || label.isBlank()) {
      throw new IllegalArgumentException("label must not be blank");
    }
    if (points == null || points.size() < 2) {
      throw new IllegalArgumentException("arrow needs at least two points");
    }
    for (DiagramPoint point : points) {
      if (point == null) {
        throw new IllegalArgumentException("arrow point must not be null");
      }
    }
    points = List.copyOf(points);
    if (!Float.isFinite(labelX) || !Float.isFinite(labelY)) {
      throw new IllegalArgumentException("label position must be finite");
    }
  }
}
