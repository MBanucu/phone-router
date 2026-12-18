package dev.mbanucu.phonerouter.core.registry;

/** Handover policy during endpoint rotation. */
public enum HandoverMode implements WireValue {
  ACK_BARRIER("ack-barrier"),
  OVERLAP_TIMER("overlap-timer"),
  IMMEDIATE("immediate");

  private final String wireValue;

  HandoverMode(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static HandoverMode fromWire(String wireValue) {
    return WireValue.fromWire(HandoverMode.class, wireValue);
  }
}
