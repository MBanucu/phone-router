package dev.mbanucu.phonerouter.core.ui;

/** Provider pool state shown on list tiles and detail pages. */
public enum ProviderPoolState {
  ACTIVE("active"),
  DEGRADED("degraded"),
  STANDBY("standby"),
  NOT_CONFIGURED("not configured");

  private final String label;

  ProviderPoolState(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
