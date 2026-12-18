package dev.mbanucu.phonerouter.core.handover;

/** Why an endpoint handover started. */
public enum HandoverReason {
  ROTATION("rotation"),
  FAILOVER("failover"),
  LEAK("leak"),
  REVOKE("revoke");

  private final String wireValue;

  HandoverReason(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static HandoverReason fromWire(String wireValue) {
    for (HandoverReason reason : values()) {
      if (reason.wireValue.equals(wireValue)) {
        return reason;
      }
    }
    throw new IllegalArgumentException("unknown handover reason: " + wireValue);
  }
}
