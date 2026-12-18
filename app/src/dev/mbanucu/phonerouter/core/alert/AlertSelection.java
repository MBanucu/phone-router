package dev.mbanucu.phonerouter.core.alert;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Alert channel selection outcome: viable channels in fallback order plus a reason. */
public record AlertSelection(List<AlertChannel> viableChannels, String reason) {
  public AlertSelection {
    if (viableChannels == null) {
      throw new IllegalArgumentException("viableChannels must not be null");
    }
    List<AlertChannel> ordered = new ArrayList<>();
    for (AlertChannel channel : viableChannels) {
      if (channel == null) {
        throw new IllegalArgumentException("viable channel must not be null");
      }
      ordered.add(channel);
    }
    viableChannels = List.copyOf(ordered);
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("reason must not be blank");
    }
    reason = reason.strip();
  }

  public Optional<AlertChannel> chosen() {
    return viableChannels.isEmpty() ? Optional.empty() : Optional.of(viableChannels.get(0));
  }
}
