package dev.mbanucu.phonerouter.core.alert;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Registry of alert channels, looked up by channel kind. */
public final class AlertChannelRegistry {
  private static final Comparator<AlertChannel> BY_KIND =
      Comparator.comparing(channel -> channel.kind().wireValue());

  private final Map<AlertChannelKind, AlertChannel> channels =
      new EnumMap<>(AlertChannelKind.class);

  public void register(AlertChannel channel) {
    if (channel == null) {
      throw new IllegalArgumentException("channel must not be null");
    }
    AlertChannelKind kind = channel.kind();
    if (kind == null) {
      throw new IllegalArgumentException("channel kind must not be null");
    }
    if (channel.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + kind.wireValue());
    }
    if (channels.containsKey(kind)) {
      throw new IllegalArgumentException("alert channel already registered: " + kind.wireValue());
    }
    channels.put(kind, channel);
  }

  public Optional<AlertChannel> find(AlertChannelKind kind) {
    if (kind == null) {
      throw new IllegalArgumentException("channel kind must not be null");
    }
    return Optional.ofNullable(channels.get(kind));
  }

  public AlertChannel require(AlertChannelKind kind) {
    return find(kind)
        .orElseThrow(
            () -> new IllegalArgumentException("unknown alert channel: " + kind.wireValue()));
  }

  public List<AlertChannel> channels() {
    List<AlertChannel> sorted = new ArrayList<>(channels.values());
    sorted.sort(BY_KIND);
    return List.copyOf(sorted);
  }

  public String capabilityTable() {
    return AlertChannelCapabilityTable.render(channels.values());
  }
}
