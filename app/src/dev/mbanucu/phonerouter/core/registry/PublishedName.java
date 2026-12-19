package dev.mbanucu.phonerouter.core.registry;

/**
 * One directory-name declaration published by a publisher gadget: the mapping from a stable
 * directory name to its local origin host:port. It holds no endpoint lease; leases are registered
 * separately.
 */
public record PublishedName(
    String name, String origin, String gadget, long generation, long expiresAt, long updatedAt) {

  public PublishedName {
    RegistryValidation.requireHostname(name, "name");
    RegistryValidation.requireOrigin(origin, "origin");
    RegistryValidation.requireText(gadget, "gadget");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    if (expiresAt <= 0) {
      throw new IllegalArgumentException("expiresAt must be positive: " + expiresAt);
    }
    RegistryValidation.requireNonNegative(updatedAt, "updatedAt");
  }
}
