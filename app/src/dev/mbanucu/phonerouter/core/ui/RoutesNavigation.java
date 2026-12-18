package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;
import java.util.Optional;

/** Routes list, detail and editor page state with deterministic back navigation. */
public final class RoutesNavigation {
  public enum Page {
    LIST,
    DETAIL,
    EDITOR
  }

  private Page page = Page.LIST;
  private Optional<String> routeName = Optional.empty();
  private boolean creating;

  public Page page() {
    return page;
  }

  public Optional<String> routeName() {
    return routeName;
  }

  public boolean creating() {
    return creating;
  }

  public void showList() {
    page = Page.LIST;
    routeName = Optional.empty();
    creating = false;
  }

  public void showDetail(String name) {
    page = Page.DETAIL;
    routeName = Optional.of(requireName(name));
    creating = false;
  }

  public void edit(String name) {
    page = Page.EDITOR;
    routeName = Optional.of(requireName(name));
    creating = false;
  }

  public void create() {
    page = Page.EDITOR;
    routeName = Optional.empty();
    creating = true;
  }

  public Page back() {
    if (page == Page.EDITOR && !creating && routeName.isPresent()) {
      page = Page.DETAIL;
      return page;
    }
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
