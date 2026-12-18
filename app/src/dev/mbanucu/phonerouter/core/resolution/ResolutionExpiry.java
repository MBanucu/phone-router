package dev.mbanucu.phonerouter.core.resolution;

import dev.mbanucu.phonerouter.core.registry.Endpoint;

/** Read-time freshness checks shared by resolution and browser redirects. */
final class ResolutionExpiry {
  private ResolutionExpiry() {}

  static boolean isExpired(Endpoint endpoint, long now) {
    return endpoint.leaseExpiresAt() <= now || endpoint.expiresAt() <= now;
  }
}
