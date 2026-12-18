package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Registry of tunnel provider plugins, looked up by concrete provider id. */
public final class TunnelProviderRegistry {
  private static final Comparator<TunnelProviderPlugin> BY_ID =
      Comparator.comparing(plugin -> plugin.id().wireValue());

  private final Map<TunnelProvider, TunnelProviderPlugin> plugins =
      new EnumMap<>(TunnelProvider.class);

  public void register(TunnelProviderPlugin plugin) {
    if (plugin == null) {
      throw new IllegalArgumentException("plugin must not be null");
    }
    TunnelProvider id = requireConcrete(plugin.id());
    if (plugin.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + id.wireValue());
    }
    if (plugins.containsKey(id)) {
      throw new IllegalArgumentException("tunnel provider already registered: " + id.wireValue());
    }
    plugins.put(id, plugin);
  }

  public Optional<TunnelProviderPlugin> find(TunnelProvider id) {
    return Optional.ofNullable(plugins.get(requireConcrete(id)));
  }

  public TunnelProviderPlugin require(TunnelProvider id) {
    return find(id)
        .orElseThrow(
            () -> new IllegalArgumentException("unknown tunnel provider: " + id.wireValue()));
  }

  public List<TunnelProviderPlugin> providers() {
    List<TunnelProviderPlugin> sorted = new ArrayList<>(plugins.values());
    sorted.sort(BY_ID);
    return List.copyOf(sorted);
  }

  public String capabilityTable() {
    return CapabilityTable.render(providers());
  }

  private static TunnelProvider requireConcrete(TunnelProvider id) {
    if (id == null) {
      throw new IllegalArgumentException("provider id must not be null");
    }
    if (id == TunnelProvider.AUTO) {
      throw new IllegalArgumentException("AUTO is not a concrete tunnel provider");
    }
    return id;
  }
}
