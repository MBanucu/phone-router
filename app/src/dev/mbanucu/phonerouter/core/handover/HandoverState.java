package dev.mbanucu.phonerouter.core.handover;

/** Lifecycle state of one endpoint handover. */
public enum HandoverState {
  AWAITING_ACKS,
  DRAINING,
  RETIRED
}
