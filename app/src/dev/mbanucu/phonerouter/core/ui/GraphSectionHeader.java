package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** Canvas placement of one section header. */
public record GraphSectionHeader(String label, int x, int y, int width, int height) {

  public GraphSectionHeader {
    Objects.requireNonNull(label, "label");
    if (label.isBlank()) {
      throw new IllegalArgumentException("label must not be blank");
    }
    if (x < 0 || y < 0) {
      throw new IllegalArgumentException("header position must not be negative");
    }
    if (width <= 0 || height <= 0) {
      throw new IllegalArgumentException("header size must be positive");
    }
  }

  public int right() {
    return x + width;
  }

  public int bottom() {
    return y + height;
  }
}
