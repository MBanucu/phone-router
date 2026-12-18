package dev.mbanucu.phonerouter.core.tunnel;

/** Authentication mode a tunnel provider requires or supports. */
public enum TunnelAuth {
  NONE("none"),
  SSH_KEY("ssh-key"),
  ACCOUNT_TOKEN("account-token");

  private final String wireValue;

  TunnelAuth(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }
}
