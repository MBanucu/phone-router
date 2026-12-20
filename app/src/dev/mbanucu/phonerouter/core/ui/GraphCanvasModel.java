package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import java.util.List;
import java.util.Objects;

/** Android-free canvas content ready to lay out and draw. */
public record GraphCanvasModel(
    String headline, String summary, String emptyText, List<GraphCanvasSection> sections) {

  public GraphCanvasModel {
    requireText(headline, "headline");
    requireText(summary, "summary");
    requireText(emptyText, "emptyText");
    Objects.requireNonNull(sections, "sections");
    for (GraphCanvasSection section : sections) {
      Objects.requireNonNull(section, "section");
    }
    sections = List.copyOf(sections);
  }

  public boolean empty() {
    return sections.isEmpty();
  }

  public int blockCount() {
    int count = 0;
    for (GraphCanvasSection section : sections) {
      count += section.blocks().size();
    }
    return count;
  }

  public int serviceCount() {
    int count = 0;
    for (GraphCanvasSection section : sections) {
      if (section.kind() == GraphNodeKind.SERVICE) {
        count += section.blocks().size();
      }
    }
    return count;
  }

  private static void requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
  }
}
