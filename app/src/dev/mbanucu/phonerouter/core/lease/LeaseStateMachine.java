package dev.mbanucu.phonerouter.core.lease;

/** Pure transition rules for the directory-owned endpoint lease state machine. */
public final class LeaseStateMachine {
  private LeaseStateMachine() {}

  /**
   * Applies one transition, rejecting skipped states and any transition out of {@link
   * LeaseState#RETIRED}. Retirement is terminal and fail-closed from every live state so expiry,
   * revocation and probe failure can always stop serving.
   */
  public static LeaseState transition(LeaseState from, LeaseState to) {
    if (from == null || to == null) {
      throw new IllegalArgumentException("lease states must not be null");
    }
    if (from == LeaseState.RETIRED) {
      throw new IllegalStateException("retired lease cannot transition to " + to.wireValue());
    }
    if (to == LeaseState.RETIRED) {
      return LeaseState.RETIRED;
    }
    boolean allowed =
        switch (from) {
          case STARTED -> to == LeaseState.REGISTERED;
          case REGISTERED -> to == LeaseState.PUBLISHED;
          case PUBLISHED -> to == LeaseState.PROBING;
          case PROBING -> to == LeaseState.ACTIVE;
          case ACTIVE -> to == LeaseState.DRAINING;
          case DRAINING -> false;
          case RETIRED -> false;
        };
    if (!allowed) {
      throw new IllegalStateException(
          "invalid lease transition " + from.wireValue() + " -> " + to.wireValue());
    }
    return to;
  }
}
