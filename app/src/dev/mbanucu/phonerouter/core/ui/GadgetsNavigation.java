package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;
import java.util.Optional;

/** Gadgets list, detail, create and reveal page state with deterministic back navigation. */
public final class GadgetsNavigation {
  public enum Page {
    LIST,
    DETAIL,
    CREATE,
    REVEAL
  }

  private Page page = Page.LIST;
  private Optional<String> gadgetName = Optional.empty();

  public Page page() {
    return page;
  }

  public Optional<String> gadgetName() {
    return gadgetName;
  }

  public boolean creating() {
    return page == Page.CREATE || page == Page.REVEAL;
  }

  public void showList() {
    page = Page.LIST;
    gadgetName = Optional.empty();
  }

  public void showDetail(String name) {
    page = Page.DETAIL;
    gadgetName = Optional.of(requireName(name));
  }

  public void create() {
    page = Page.CREATE;
    gadgetName = Optional.empty();
  }

  public void showReveal(String name) {
    page = Page.REVEAL;
    gadgetName = Optional.of(requireName(name));
  }

  public Page back() {
    showList();
    return page;
  }

  private static String requireName(String name) {
    String value = Objects.requireNonNull(name, "name").strip();
    if (value.isEmpty()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    return value;
  }
}
