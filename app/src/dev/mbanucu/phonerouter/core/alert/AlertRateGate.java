package dev.mbanucu.phonerouter.core.alert;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;

/** Deduplicates identical alerts and limits how many alerts one service can fire per window. */
final class AlertRateGate {
  private static final int MAX_TRACKED_KEYS = 1024;

  private final Map<String, Long> lastSeen = new HashMap<>();
  private final Map<String, ServiceWindow> windows = new HashMap<>();

  synchronized Optional<String> rejection(AlertEvent event, long now, AlertStrategy strategy) {
    if (isDuplicate(event, now, strategy.dedupeWindowMillis())) {
      return Optional.of("duplicate alert");
    }
    ServiceWindow window = windowFor(event.service(), now, strategy.rateWindowMillis());
    if (window.count() >= strategy.maxPerWindow()) {
      return Optional.of("rate limit reached for service " + event.service());
    }
    lastSeen.put(event.dedupeKey(), now);
    windows.put(event.service(), new ServiceWindow(window.start(), window.count() + 1));
    prune(now, strategy.dedupeWindowMillis());
    return Optional.empty();
  }

  private boolean isDuplicate(AlertEvent event, long now, long dedupeWindowMillis) {
    if (dedupeWindowMillis == 0) {
      return false;
    }
    Long previous = lastSeen.get(event.dedupeKey());
    return previous != null && now >= previous && now - previous < dedupeWindowMillis;
  }

  private ServiceWindow windowFor(String service, long now, long rateWindowMillis) {
    ServiceWindow existing = windows.get(service);
    if (existing == null || now < existing.start() || now - existing.start() >= rateWindowMillis) {
      return new ServiceWindow(now, 0);
    }
    return existing;
  }

  private void prune(long now, long dedupeWindowMillis) {
    if (lastSeen.size() <= MAX_TRACKED_KEYS) {
      return;
    }
    Iterator<Map.Entry<String, Long>> iterator = lastSeen.entrySet().iterator();
    while (iterator.hasNext()) {
      long seenAt = iterator.next().getValue();
      if (now - seenAt >= dedupeWindowMillis) {
        iterator.remove();
      }
    }
  }

  private record ServiceWindow(long start, int count) {}
}
