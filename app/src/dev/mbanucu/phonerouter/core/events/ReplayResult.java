package dev.mbanucu.phonerouter.core.events;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Outcome of replaying missed events: the replayed events in `seq` order plus services whose cursor
 * is older than the replay window and must take the snapshot instead.
 */
public record ReplayResult(List<EndpointEvent> events, Set<String> resyncServices) {
  public ReplayResult {
    events = List.copyOf(Objects.requireNonNull(events, "events"));
    resyncServices = Set.copyOf(Objects.requireNonNull(resyncServices, "resyncServices"));
  }
}
