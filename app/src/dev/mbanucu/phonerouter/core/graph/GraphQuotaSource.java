package dev.mbanucu.phonerouter.core.graph;

import java.util.Optional;

/** Supplies the current provider quota reading for the directory network graph. */
@FunctionalInterface
public interface GraphQuotaSource {
  GraphQuotaSource NONE = Optional::empty;

  Optional<GraphQuota> ngrokQuota();
}
