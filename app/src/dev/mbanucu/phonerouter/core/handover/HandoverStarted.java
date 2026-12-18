package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.registry.Endpoint;

/** Result of starting one handover: its id, the flipped endpoint, and the state at start. */
public record HandoverStarted(String handoverId, Endpoint endpoint, HandoverState state) {

  public HandoverStarted {
    HandoverValidation.requireText(handoverId, "handoverId");
    HandoverValidation.requirePresent(endpoint, "endpoint");
    HandoverValidation.requirePresent(state, "state");
  }
}
