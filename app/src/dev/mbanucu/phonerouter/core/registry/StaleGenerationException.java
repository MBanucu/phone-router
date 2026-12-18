package dev.mbanucu.phonerouter.core.registry;

/** Thrown when an endpoint proposal carries a generation older than the stored one. */
public final class StaleGenerationException extends IllegalStateException {
  public StaleGenerationException(String service, long staleGeneration, long currentGeneration) {
    super(
        "stale generation "
            + staleGeneration
            + " for service "
            + service
            + "; current generation "
            + currentGeneration);
  }
}
