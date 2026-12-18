package dev.mbanucu.phonerouter.core.ui;

/** User-facing gadget connection/token state rendered by list tiles and detail. */
public enum GadgetConnectionState {
  CONNECTED("connected"),
  OFFLINE("offline"),
  REVOKED("revoked");

  private final String label;

  GadgetConnectionState(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
