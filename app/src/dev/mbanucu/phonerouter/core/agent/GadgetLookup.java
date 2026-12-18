package dev.mbanucu.phonerouter.core.agent;

import java.util.Optional;

/** Resolves the gadget that owns an agent's bearer token. */
@FunctionalInterface
public interface GadgetLookup {
  /** Gadget name for the token, or empty when the token is unknown or revoked. */
  Optional<String> gadgetFor(String bearerToken);
}
