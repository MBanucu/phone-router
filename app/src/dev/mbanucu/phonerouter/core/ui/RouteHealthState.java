package dev.mbanucu.phonerouter.core.ui;

/** Semantic health shown on a Routes list tile or detail page. */
public enum RouteHealthState {
  HEALTHY("healthy"),
  UNHEALTHY("unhealthy"),
  UNKNOWN("unknown"),
  EXPIRED("expired"),
  NO_ENDPOINT("no endpoint"),
  LOCAL_ONLY("local-only");

  private final String label;

  RouteHealthState(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
