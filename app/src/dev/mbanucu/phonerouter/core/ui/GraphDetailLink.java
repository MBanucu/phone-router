package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** Tappable related block or connection shown on a graph detail page. */
public record GraphDetailLink(String targetId, String typeLabel, String title, String subtitle) {

  public GraphDetailLink {
    targetId = requireText(targetId, "targetId");
    typeLabel = requireText(typeLabel, "typeLabel");
    title = requireText(title, "title");
    subtitle = requireText(subtitle, "subtitle");
  }

  private static String requireText(String value, String name) {
    Objects.requireNonNull(value, name);
    if (value.isBlank()) {
      throw new IllegalArgumentException(name + " must not be blank");
    }
    return value;
  }
}
