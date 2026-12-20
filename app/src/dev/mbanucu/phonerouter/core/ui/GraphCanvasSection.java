package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import java.util.List;
import java.util.Objects;

/** Canvas section that groups blocks of one directory graph node kind under one header. */
public record GraphCanvasSection(GraphNodeKind kind, String label, List<GraphBlock> blocks) {

  public GraphCanvasSection {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(label, "label");
    if (label.isBlank()) {
      throw new IllegalArgumentException("label must not be blank");
    }
    Objects.requireNonNull(blocks, "blocks");
    if (blocks.isEmpty()) {
      throw new IllegalArgumentException("blocks must not be empty");
    }
    for (GraphBlock block : blocks) {
      Objects.requireNonNull(block, "block");
    }
    blocks = List.copyOf(blocks);
  }
}
