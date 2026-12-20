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
}
