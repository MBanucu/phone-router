package dev.mbanucu.phonerouter.core.events;

import java.util.Collection;
import java.util.Map;

/** Reads endpoint events newer than a subscriber's per-service `since` generation. */
@FunctionalInterface
public interface EventReplay {
  /**
   * Events for the given services whose generation is above the client's `since` generation. A
   * service whose missed events fell out of the replay window returns no events and is listed in
   * `resyncServices`, so the subscriber's snapshot is the fallback.
   */
  ReplayResult replay(Collection<String> services, Map<String, Long> since);
}
