package dev.mbanucu.phonerouter.core.controlplane;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Registry of control-plane transports, looked up by transport kind. */
public final class ControlPlaneTransportRegistry {
  private static final Comparator<ControlPlaneTransport> BY_KIND =
      Comparator.comparing(transport -> transport.kind().wireValue());

  private final Map<ControlPlaneTransportKind, ControlPlaneTransport> transports =
      new EnumMap<>(ControlPlaneTransportKind.class);

  public void register(ControlPlaneTransport transport) {
    if (transport == null) {
      throw new IllegalArgumentException("transport must not be null");
    }
    ControlPlaneTransportKind kind = transport.kind();
    if (kind == null) {
      throw new IllegalArgumentException("transport kind must not be null");
    }
    if (transport.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + kind.wireValue());
    }
    if (transports.containsKey(kind)) {
      throw new IllegalArgumentException(
          "control-plane transport already registered: " + kind.wireValue());
    }
    transports.put(kind, transport);
  }

  public Optional<ControlPlaneTransport> find(ControlPlaneTransportKind kind) {
    if (kind == null) {
      throw new IllegalArgumentException("transport kind must not be null");
    }
    return Optional.ofNullable(transports.get(kind));
  }

  public ControlPlaneTransport require(ControlPlaneTransportKind kind) {
    return find(kind)
        .orElseThrow(() ->
            new IllegalArgumentException("unknown control-plane transport: " + kind.wireValue()));
  }

  public List<ControlPlaneTransport> transports() {
    List<ControlPlaneTransport> sorted = new ArrayList<>(transports.values());
    sorted.sort(BY_KIND);
    return List.copyOf(sorted);
  }

  public String capabilityTable() {
    return ControlPlaneTransportCapabilityTable.render(transports.values());
  }
}
