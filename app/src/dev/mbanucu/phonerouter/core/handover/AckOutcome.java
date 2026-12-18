package dev.mbanucu.phonerouter.core.handover;

/** Result of applying one subscriber acknowledgement to a handover. */
public enum AckOutcome {
  RECORDED,
  DUPLICATE,
  NOT_REQUIRED,
  RETIRED
}
