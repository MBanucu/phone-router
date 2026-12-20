package dev.mbanucu.phonerouter.core.state;

import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaSnapshot;
import dev.mbanucu.phonerouter.core.ui.ServiceListSnapshot;
import dev.mbanucu.phonerouter.core.ui.TokenManagementView;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable app state rendered by UI screens and updated by UI/adb callers through the store. */
public record AppStateSnapshot(
    boolean running,
    boolean killSwitchEngaged,
    boolean tokensAvailable,
    ServiceListSnapshot services,
    ProviderQuotaSnapshot quota,
    NgrokQuotaMeter ngrokQuota,
    TokenManagementView tokens,
    List<GadgetSummary> gadgets,
    List<GadgetPresence> gadgetPresence,
    List<AppChange> recentChanges,
    Map<AppScreen, Integer> unreadChanges,
    int changeSequence,
    NetworkGraph graph) {

  public AppStateSnapshot {
    Objects.requireNonNull(services, "services");
    Objects.requireNonNull(quota, "quota");
    Objects.requireNonNull(ngrokQuota, "ngrokQuota");
    Objects.requireNonNull(tokens, "tokens");
    Objects.requireNonNull(graph, "graph");
    gadgets = List.copyOf(Objects.requireNonNull(gadgets, "gadgets"));
    gadgetPresence = List.copyOf(Objects.requireNonNull(gadgetPresence, "gadgetPresence"));
    recentChanges = List.copyOf(Objects.requireNonNull(recentChanges, "recentChanges"));
    EnumMap<AppScreen, Integer> badges = new EnumMap<>(AppScreen.class);
    for (Map.Entry<AppScreen, Integer> entry :
        Objects.requireNonNull(unreadChanges, "unreadChanges").entrySet()) {
      AppScreen screen = Objects.requireNonNull(entry.getKey(), "unread screen");
      int count = Objects.requireNonNull(entry.getValue(), "unread count");
      if (count < 0) {
        throw new IllegalArgumentException("unread count must not be negative: " + count);
      }
      if (count > 0) {
        badges.put(screen, count);
      }
    }
    unreadChanges = Collections.unmodifiableMap(badges);
    if (changeSequence < 0) {
      throw new IllegalArgumentException("changeSequence must not be negative: " + changeSequence);
    }
  }

  public int unreadCount(AppScreen screen) {
    return unreadChanges.getOrDefault(Objects.requireNonNull(screen, "screen"), 0);
  }

  public int totalUnreadChanges() {
    int total = 0;
    for (int count : unreadChanges.values()) {
      total += count;
    }
    return total;
  }
}
