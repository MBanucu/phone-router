package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Registry of tunnel provider plugins, keyed by concrete provider id and transport protocol. */
public final class TunnelProviderRegistry {
  private static final Comparator<Map.Entry<ProviderProtocol, TunnelProviderPlugin>> BY_ID =
      Comparator.<Map.Entry<ProviderProtocol, TunnelProviderPlugin>, String>comparing(
              entry -> entry.getValue().id().wireValue())
          .thenComparing(entry -> entry.getKey().protocol().wireValue());

  private final Map<ProviderProtocol, TunnelProviderPlugin> plugins = new LinkedHashMap<>();
  private final Map<ProviderProtocol, TunnelProviderPluginFactory> factories =
      new LinkedHashMap<>();
  private final Map<ProviderProtocol, TunnelProviderPlugin> latestCreated =
      new ConcurrentHashMap<>();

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
    validatePrototype(prototype);
    TunnelProvider id = ConcreteProvider.require(prototype.id());
    for (TunnelProtocol protocol : prototype.capabilities().protocols()) {
      ProviderProtocol key = new ProviderProtocol(id, protocol);
      if (plugins.containsKey(key)) {
        throw new IllegalArgumentException(
            "tunnel provider already registered: " + id.wireValue() + " " + protocol.wireValue());
      }
      plugins.put(key, prototype);
      factories.put(key, factory);
    }
  }

  public Optional<TunnelProviderPlugin> find(TunnelProvider id) {
    TunnelProvider concrete = ConcreteProvider.require(id);
    for (TunnelProtocol protocol : TunnelProtocol.values()) {
      TunnelProviderPlugin plugin = plugins.get(new ProviderProtocol(concrete, protocol));
      if (plugin != null) {
        return Optional.of(plugin);
      }
    }
    return Optional.empty();
  }

  /** Finds the plugin variant registered for one provider and transport protocol. */
  public Optional<TunnelProviderPlugin> find(TunnelProvider id, TunnelProtocol protocol) {
    TunnelProvider concrete = ConcreteProvider.require(id);
    if (protocol == null) {
      throw new IllegalArgumentException("protocol must not be null");
    }
    return Optional.ofNullable(plugins.get(new ProviderProtocol(concrete, protocol)));
  }

  public TunnelProviderPlugin require(TunnelProvider id) {
    return find(id)
        .orElseThrow(
            () -> new IllegalArgumentException("unknown tunnel provider: " + id.wireValue()));
  }

  /** Creates a fresh plugin instance for one tunnel lifecycle. */
  public TunnelProviderPlugin create(TunnelProvider id) {
    TunnelProvider concrete = ConcreteProvider.require(id);
    for (TunnelProtocol protocol : TunnelProtocol.values()) {
      if (plugins.containsKey(new ProviderProtocol(concrete, protocol))) {
        return create(concrete, protocol);
      }
    }
    throw new IllegalArgumentException("unknown tunnel provider: " + concrete.wireValue());
  }

  /** Creates the plugin variant registered for one provider and transport protocol. */
  public TunnelProviderPlugin create(TunnelProvider id, TunnelProtocol protocol) {
    TunnelProvider concrete = ConcreteProvider.require(id);
    if (protocol == null) {
      throw new IllegalArgumentException("protocol must not be null");
    }
    TunnelProviderPluginFactory factory = factories.get(new ProviderProtocol(concrete, protocol));
    if (factory == null) {
      throw new IllegalArgumentException(
          "unknown tunnel provider: " + concrete.wireValue() + " " + protocol.wireValue());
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
    if (created.capabilities() == null || !created.capabilities().supportsProtocol(protocol)) {
      throw new IllegalStateException(
          "tunnel provider factory for "
              + concrete.wireValue()
              + " does not support "
              + protocol.wireValue());
    }
    latestCreated.put(new ProviderProtocol(concrete, protocol), created);
    return created;
  }

  /**
   * Health of the most recently created plugin for a provider variant, falling back to the
   * registered prototype before the first tunnel lifecycle; selector filtering sees live state.
   */
  public EndpointHealth health(TunnelProvider id, TunnelProtocol protocol) {
    TunnelProvider concrete = ConcreteProvider.require(id);
    if (protocol == null) {
      throw new IllegalArgumentException("protocol must not be null");
    }
    ProviderProtocol key = new ProviderProtocol(concrete, protocol);
    TunnelProviderPlugin plugin = latestCreated.get(key);
    if (plugin == null) {
      plugin = plugins.get(key);
    }
    if (plugin == null) {
      throw new IllegalArgumentException(
          "unknown tunnel provider: " + concrete.wireValue() + " " + protocol.wireValue());
    }
    return plugin.health();
  }

  /** One prototype per registered provider id, sorted by id. */
  public List<TunnelProviderPlugin> providers() {
    List<TunnelProviderPlugin> distinct = new ArrayList<>();
    Map<TunnelProvider, TunnelProviderPlugin> byId = new LinkedHashMap<>();
    for (Map.Entry<ProviderProtocol, TunnelProviderPlugin> entry :
        plugins.entrySet().stream().sorted(BY_ID).toList()) {
      byId.putIfAbsent(entry.getKey().provider(), entry.getValue());
    }
    distinct.addAll(byId.values());
    distinct.sort(Comparator.comparing(plugin -> plugin.id().wireValue()));
    return List.copyOf(distinct);
  }

  /** Every distinct provider and protocol variant plugin, sorted by provider id then protocol. */
  public List<TunnelProviderPlugin> protocolVariants() {
    List<TunnelProviderPlugin> variants = new ArrayList<>();
    for (Map.Entry<ProviderProtocol, TunnelProviderPlugin> entry :
        plugins.entrySet().stream().sorted(BY_ID).toList()) {
      if (!variants.contains(entry.getValue())) {
        variants.add(entry.getValue());
      }
    }
    return List.copyOf(variants);
  }

  /** Distinct registered provider ids in id order. */
  public List<TunnelProvider> providerIds() {
    List<TunnelProvider> ids = new ArrayList<>();
    for (TunnelProviderPlugin plugin : providers()) {
      TunnelProvider id = plugin.id();
      if (!ids.contains(id)) {
        ids.add(id);
      }
    }
    return List.copyOf(ids);
  }

  public String capabilityTable() {
    return CapabilityTable.render(protocolVariants());
  }

  private static void validatePrototype(TunnelProviderPlugin prototype) {
    if (prototype == null) {
      throw new IllegalArgumentException("factory must create a plugin");
    }
    TunnelProvider id = ConcreteProvider.require(prototype.id());
    if (prototype.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + id.wireValue());
    }
  }

  private record ProviderProtocol(TunnelProvider provider, TunnelProtocol protocol) {}
}
