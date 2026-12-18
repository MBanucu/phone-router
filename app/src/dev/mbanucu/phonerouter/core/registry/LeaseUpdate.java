package dev.mbanucu.phonerouter.core.registry;

/** Health and lease deadline applied to an endpoint by an agent heartbeat. */
public record LeaseUpdate(EndpointHealth health, long now, long leaseExpiresAt) {

  public LeaseUpdate {
    RegistryValidation.requirePresent(health, "health");
    RegistryValidation.requireNonNegative(now, "now");
    if (leaseExpiresAt <= now) {
      throw new IllegalArgumentException("leaseExpiresAt must be after now: " + leaseExpiresAt);
    }
  }
}
