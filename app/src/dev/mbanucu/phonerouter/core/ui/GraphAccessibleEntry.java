package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One screen-reader entry for a graph block or connection arrow in the accessible list. */
public record GraphAccessibleEntry(
    String targetId,
    GraphDetailTargetType targetType,
    String typeLabel,
    String title,
    String subtitle,
    String description) {

  public GraphAccessibleEntry {
    requireText(targetId, "targetId");
    Objects.requireNonNull(targetType, "targetType");
    requireText(typeLabel, "typeLabel");
    requireText(title, "title");
    requireText(subtitle, "subtitle");
    requireText(description, "description");
  }

  private static void requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
  }
}
