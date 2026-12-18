package dev.mbanucu.phonerouter.core.events;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Registry of event transports, looked up by transport kind. */
public final class EventTransportRegistry {
  private static final Comparator<EventTransport> BY_KIND =
      Comparator.comparing(transport -> transport.kind().wireValue());

  private final Map<EventTransportKind, EventTransport> transports =
      new EnumMap<>(EventTransportKind.class);

  public void register(EventTransport transport) {
    if (transport == null) {
      throw new IllegalArgumentException("transport must not be null");
    }
    EventTransportKind kind = transport.kind();
    if (kind == null) {
      throw new IllegalArgumentException("transport kind must not be null");
    }
    if (transport.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + kind.wireValue());
    }
    if (transports.containsKey(kind)) {
      throw new IllegalArgumentException("event transport already registered: " + kind.wireValue());
    }
    transports.put(kind, transport);
  }

  public Optional<EventTransport> find(EventTransportKind kind) {
    if (kind == null) {
      throw new IllegalArgumentException("transport kind must not be null");
    }
    return Optional.ofNullable(transports.get(kind));
  }

  public EventTransport require(EventTransportKind kind) {
    return find(kind)
        .orElseThrow(
            () -> new IllegalArgumentException("unknown event transport: " + kind.wireValue()));
  }

  public List<EventTransport> transports() {
    List<EventTransport> sorted = new ArrayList<>(transports.values());
    sorted.sort(BY_KIND);
    return List.copyOf(sorted);
  }

  public String capabilityTable() {
    return EventTransportCapabilityTable.render(transports.values());
  }
}
