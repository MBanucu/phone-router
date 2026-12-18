package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One endpoint/route owned by a gadget as shown on its detail page. */
public record GadgetRouteView(String name, String target, String summary) {
  public GadgetRouteView {
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(summary, "summary");
  }
}
