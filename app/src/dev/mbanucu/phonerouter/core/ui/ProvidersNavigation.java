package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;
import java.util.Optional;

/** Providers list and detail page state with deterministic back navigation. */
public final class ProvidersNavigation {
  public enum Page {
    LIST,
    DETAIL
  }

  private Page page = Page.LIST;
  private Optional<String> provider = Optional.empty();

  public Page page() {
    return page;
  }

  public Optional<String> provider() {
    return provider;
  }

  public void showList() {
    page = Page.LIST;
    provider = Optional.empty();
  }

  public void showDetail(String name) {
    page = Page.DETAIL;
    provider = Optional.of(requireName(name));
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
