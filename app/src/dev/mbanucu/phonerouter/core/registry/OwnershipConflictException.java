package dev.mbanucu.phonerouter.core.registry;

/** Thrown when a claim reuses a stored generation owned by a different gadget. */
public final class OwnershipConflictException extends IllegalStateException {
  public OwnershipConflictException(
      String service, long generation, String owner, String claimant) {
    super(
        "generation "
            + generation
            + " for service "
            + service
            + " is owned by "
            + owner
            + "; rejected claim by "
            + claimant);
  }
}
