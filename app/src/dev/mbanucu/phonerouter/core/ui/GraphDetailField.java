package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One labelled value shown on a graph block or arrow detail page. */
public record GraphDetailField(String label, String value) {

  public GraphDetailField {
    label = requireText(label, "label");
    value = requireText(value, "value");
  }

  private static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
    return value;
  }
}
