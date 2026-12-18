package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** Rendered service list text for one point in time. */
public record ServiceListView(boolean empty, String text) {
  public ServiceListView {
    Objects.requireNonNull(text, "text");
  }
}
