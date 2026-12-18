package dev.mbanucu.phonerouter.core.state;

import java.util.OptionalLong;

/** Live connection state and last protocol activity reported for one gadget. */
public record GadgetPresence(String gadget, boolean connected, OptionalLong lastSeenAt) {
  public GadgetPresence {
    if (gadget == null || gadget.isBlank()) {
      throw new IllegalArgumentException("gadget must not be blank");
    }
    if (lastSeenAt == null) {
      throw new IllegalArgumentException("lastSeenAt must not be null");
    }
    if (lastSeenAt.isPresent() && lastSeenAt.getAsLong() < 0) {
      throw new IllegalArgumentException("lastSeenAt must not be negative");
    }
  }
}
