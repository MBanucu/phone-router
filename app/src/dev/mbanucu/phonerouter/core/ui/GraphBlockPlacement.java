package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.GraphState;

/** One graph block rectangle with its title, kind/state subtitle and visual tone. */
public record GraphBlockPlacement(
    String nodeId,
    GraphNodeKind kind,
    String title,
    String subtitle,
    GraphState state,
    GraphStateTone tone,
    float left,
    float top,
    float width,
    float height) {

  public GraphBlockPlacement {
    if (nodeId == null || nodeId.isBlank()) {
      throw new IllegalArgumentException("nodeId must not be blank");
    }
    if (kind == null) {
      throw new IllegalArgumentException("kind must not be null");
    }
    if (title == null || title.isBlank()) {
      throw new IllegalArgumentException("title must not be blank");
    }
    if (subtitle == null || subtitle.isBlank()) {
      throw new IllegalArgumentException("subtitle must not be blank");
    }
    if (state == null) {
      throw new IllegalArgumentException("state must not be null");
    }
    if (tone == null) {
      throw new IllegalArgumentException("tone must not be null");
    }
    if (!Float.isFinite(left)
        || !Float.isFinite(top)
        || !Float.isFinite(width)
        || !Float.isFinite(height)
        || width <= 0f
        || height <= 0f) {
      throw new IllegalArgumentException("block rectangle must be finite and positive");
    }
  }

  public float right() {
    return left + width;
  }

  public float bottom() {
    return top + height;
  }

  public float centerX() {
    return left + width / 2f;
  }

  public float centerY() {
    return top + height / 2f;
  }
}
