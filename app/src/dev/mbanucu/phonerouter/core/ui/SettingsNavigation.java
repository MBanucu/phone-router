package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** Settings section list/subpage state with deterministic back navigation. */
public final class SettingsNavigation {
  public enum Page {
    LIST("Settings"),
    RELIABILITY("Reliability"),
    ADB_SURFACE("ADB control surface"),
    NGROK("Ngrok account usage"),
    DOMAIN("Ngrok domain"),
    LIFECYCLE("Directory lifecycle"),
    DANGER("Danger zone");

    private final String label;

    Page(String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }
  }

  private Page page = Page.LIST;

  public Page page() {
    return page;
  }

  public void showList() {
    page = Page.LIST;
  }

  public void open(Page next) {
    Page required = Objects.requireNonNull(next, "page");
    if (required == Page.LIST) {
      showList();
      return;
    }
    page = required;
  }

  public Page back() {
    showList();
    return page;
  }
}
