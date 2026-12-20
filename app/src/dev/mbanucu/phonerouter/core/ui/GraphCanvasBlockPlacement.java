package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** Canvas placement of one graph block. */
public record GraphCanvasBlockPlacement(GraphBlock block, int x, int y, int width, int height) {

  public GraphCanvasBlockPlacement {
    Objects.requireNonNull(block, "block");
    if (x < 0 || y < 0) {
      throw new IllegalArgumentException("block position must not be negative");
    }
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("block size must be positive");
    }
  }

  public int right() {
    return x + width;
  }

  public int bottom() {
    return y + height;
  }
}
