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
  private final Map<TunnelProvider, TunnelProviderPluginFactory> factories =
      new EnumMap<>(TunnelProvider.class);

  public void register(TunnelProviderPlugin plugin) {
    if (plugin == null) {
      throw new IllegalArgumentException("plugin must not be null");
    }
    registerFactory(() -> plugin);
  }

  /** Registers a factory that supplies a fresh plugin for every tunnel lifecycle. */
  public void registerFactory(TunnelProviderPluginFactory factory) {
    if (factory == null) {
      throw new IllegalArgumentException("factory must not be null");
    }
    TunnelProviderPlugin prototype = factory.create();
    if (prototype == null) {
      throw new IllegalArgumentException("factory must create a plugin");
    }
    TunnelProvider id = ConcreteProvider.require(prototype.id());
    if (prototype.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + id.wireValue());
    }
    if (plugins.containsKey(id)) {
      throw new IllegalArgumentException("tunnel provider already registered: " + id.wireValue());
    }
    plugins.put(id, prototype);
    factories.put(id, factory);
  }

  public Optional<TunnelProviderPlugin> find(TunnelProvider id) {
    return Optional.ofNullable(plugins.get(ConcreteProvider.require(id)));
  }

  public TunnelProviderPlugin require(TunnelProvider id) {
    return find(id)
        .orElseThrow(
            () -> new IllegalArgumentException("unknown tunnel provider: " + id.wireValue()));
  }

  /** Creates a fresh plugin instance for one tunnel lifecycle. */
  public TunnelProviderPlugin create(TunnelProvider id) {
    TunnelProvider concrete = ConcreteProvider.require(id);
    TunnelProviderPluginFactory factory = factories.get(concrete);
    if (factory == null) {
      throw new IllegalArgumentException("unknown tunnel provider: " + concrete.wireValue());
    }
    TunnelProviderPlugin created = factory.create();
    if (created == null) {
      throw new IllegalStateException(
          "tunnel provider factory returned null: " + concrete.wireValue());
    }
    if (created.id() != concrete) {
      throw new IllegalStateException(
          "tunnel provider factory for "
              + concrete.wireValue()
              + " created "
              + created.id().wireValue());
    }
    return created;
  }

  public List<TunnelProviderPlugin> providers() {
    List<TunnelProviderPlugin> sorted = new ArrayList<>(plugins.values());
    sorted.sort(BY_ID);
    return List.copyOf(sorted);
  }

  public String capabilityTable() {
    return CapabilityTable.render(providers());
  }
}
