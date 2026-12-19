package dev.mbanucu.phonerouter.core.agent;

import java.util.Optional;

/** Blocking lookup port used by resolution to ask the owning publisher for a lease. */
@FunctionalInterface
public interface OnDemandLeaseSource {
  Optional<OnDemandLease> request(String gadget, String service, long timeoutMillis);
}
