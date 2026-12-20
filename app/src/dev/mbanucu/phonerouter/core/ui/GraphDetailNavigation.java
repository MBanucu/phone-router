package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;
import java.util.Optional;

/** Graph diagram and block/arrow detail page state with deterministic back navigation. */
public final class GraphDetailNavigation {
  public enum Page {
    DIAGRAM,
    DETAIL
  }

  private Page page = Page.DIAGRAM;
  private Optional<String> targetId = Optional.empty();

  public Page page() {
    return page;
  }

  public Optional<String> targetId() {
    return targetId;
  }

  public void showDetail(String id) {
    page = Page.DETAIL;
    targetId = Optional.of(requireId(id));
  }

  public void showDiagram() {
    page = Page.DIAGRAM;
    targetId = Optional.empty();
  }

  public Page back() {
    showDiagram();
    return page;
  }

  private static String requireId(String id) {
    String value = Objects.requireNonNull(id, "id").strip();
    if (value.isEmpty()) {
      throw new IllegalArgumentException("id must not be blank");
    }
    return value;
  }
}
