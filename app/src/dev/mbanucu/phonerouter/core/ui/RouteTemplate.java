package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** Named preset that fills the route form only; it never writes a route by itself. */
public record RouteTemplate(String title, RouteForm form) {
  public RouteTemplate {
    if (title == null || title.isBlank()) {
      throw new IllegalArgumentException("title must not be blank");
    }
    form = Objects.requireNonNull(form, "form");
  }
}
