package dev.mbanucu.phonerouter.core.state;

/** Top-level UI destinations used to route change badges before the screen split lands. */
public enum AppScreen {
  STATUS("Status"),
  ROUTES("Routes"),
  GADGETS("Gadgets"),
  PROVIDERS("Providers"),
  GRAPH("Graph"),
  AUDIT("Audit"),
  SETTINGS("Settings");

  private final String label;

  AppScreen(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
