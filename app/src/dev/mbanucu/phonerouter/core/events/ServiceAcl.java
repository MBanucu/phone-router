package dev.mbanucu.phonerouter.core.events;

import java.util.Set;

/** Decides which services a subscriber token may watch. */
@FunctionalInterface
public interface ServiceAcl {
  /** Services the bearer token may subscribe to; empty when the token grants nothing. */
  Set<String> allowedServices(String bearerToken);
}
