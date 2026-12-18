package dev.mbanucu.phonerouter.core.events;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Reads endpoint events newer than a subscriber's per-service `since` generation. */
@FunctionalInterface
public interface EventReplay {
  /** Events for the given services whose generation is above the client's `since` generation. */
  List<EndpointEvent> replay(Collection<String> services, Map<String, Long> since);
}
