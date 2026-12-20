package dev.mbanucu.phonerouter.core.state;

/** Top-level UI destinations used to route change badges before the screen split lands. */
public enum AppScreen {
  STATUS("Status"),
  GRAPH("Graph"),
  ROUTES("Routes"),
  GADGETS("Gadgets"),
  PROVIDERS("Providers"),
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
