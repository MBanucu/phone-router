package dev.mbanucu.phonerouter.core.handover;

/** Why an endpoint handover started. */
public enum HandoverReason {
  ROTATION,
  FAILOVER,
  LEAK,
  REVOKE
}
