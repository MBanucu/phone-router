package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Starts, restarts, rotates and stops phone-managed tunnels through provider plugins and registers
 * their endpoints in the directory.
 */
public final class TunnelSupervisor {
  private static final String PHONE_GADGET = "phone";
  private static final Duration DEFAULT_ENDPOINT_LIFETIME = Duration.ofHours(24);

  private final TunnelProviderRegistry registry;
  private final ProviderSelector selector;
  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;
  private final TunnelHealthProbe healthProbe;
  private final Map<String, ActiveTunnel> running = new LinkedHashMap<>();
  private final Map<RetiredKey, TunnelProviderPlugin> retiring = new HashMap<>();

  public TunnelSupervisor(
      TunnelProviderRegistry registry, ProviderSelector selector, SqliteEndpointDao endpoints) {
    this(registry, selector, endpoints, System::currentTimeMillis);
  }

  public TunnelSupervisor(
      TunnelProviderRegistry registry,
      ProviderSelector selector,
      SqliteEndpointDao endpoints,
      LongSupplier clock) {
    this(registry, selector, endpoints, clock, new HttpTunnelHealthProbe());
  }

  public TunnelSupervisor(
      TunnelProviderRegistry registry,
      ProviderSelector selector,
      SqliteEndpointDao endpoints,
      LongSupplier clock,
      TunnelHealthProbe healthProbe) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.selector = Objects.requireNonNull(selector, "selector");
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.healthProbe = Objects.requireNonNull(healthProbe, "healthProbe");
  }

  /** Selects a provider, starts its tunnel for the configured port and registers the endpoint. */
  public synchronized Endpoint start(ManagedService service) {
    Objects.requireNonNull(service, "service");
    if (running.containsKey(service.service())) {
      throw new IllegalStateException("tunnel already running for service: " + service.service());
    }
    long now = clock.getAsLong();
    TunnelProvider provider = selectProvider(service, now);
    TunnelProviderPlugin plugin = registry.create(provider);
    try {
      TunnelEndpoint tunnel = plugin.start(service.localPort());
      requireHealthy(service.service(), tunnel.address());
      Endpoint registered = register(service.service(), tunnel, now);
      running.put(
          service.service(),
          new ActiveTunnel(service, plugin, registered, now, lifetime(tunnel, now)));
      return registered;
    } catch (RuntimeException error) {
      plugin.stop();
      throw error;
    }
  }

  /**
   * Replaces a service's tunnel after a config change: stops the running plugin first, keeps the
   * old endpoint row so the new registration advances the generation, and withdraws the endpoint if
   * the replacement fails to start.
   */
  public synchronized Endpoint restart(ManagedService service) {
    Objects.requireNonNull(service, "service");
    stopTunnels(service.service());
    try {
      return start(service);
    } catch (RuntimeException error) {
      endpoints.withdrawByService(service.service());
      throw error;
    }
  }

  /** Stops the service's running tunnel (if any) and withdraws its registered endpoint. */
  public synchronized void stop(String service) {
    String name = requireService(service);
    stopTunnels(name);
    endpoints.withdrawByService(name);
  }

  /** Stops every running tunnel and withdraws its registered endpoint. */
  public synchronized void stopAll() {
    Set<String> services = new LinkedHashSet<>(running.keySet());
    for (RetiredKey key : retiring.keySet()) {
      services.add(key.service());
    }
    for (String service : services) {
      stop(service);
    }
  }

  /** Configurations of all currently running managed tunnels, in start order. */
  public synchronized List<ManagedService> activeServices() {
    return running.values().stream().map(ActiveTunnel::service).toList();
  }

  /**
   * Epoch-millis instant at which a service's tunnel should rotate, or empty without a lifetime.
   */
  public synchronized Optional<Long> rotationDueAt(String service) {
    ActiveTunnel active = running.get(requireService(service));
    if (active == null) {
      return Optional.empty();
    }
    return active
        .lifetime()
        .map(lifetime -> ProviderLifetimeTable.acquireAt(active.issuedAt(), lifetime));
  }

  /** Current registry endpoint of a running managed tunnel. */
  public synchronized Optional<Endpoint> activeEndpoint(String service) {
    ActiveTunnel active = running.get(requireService(service));
    return active == null ? Optional.empty() : Optional.of(active.endpoint());
  }

  synchronized ManagedService requireActiveService(String service) {
    ActiveTunnel active = running.get(requireService(service));
    if (active == null) {
      throw new IllegalStateException("tunnel not running for service: " + service);
    }
    return active.service();
  }

  /** Starts a healthy replacement tunnel without touching the current primary. */
  synchronized TunnelAcquisition acquireReplacement(ManagedService service, long now) {
    Objects.requireNonNull(service, "service");
    ActiveTunnel current = running.get(service.service());
    if (current == null) {
      throw new IllegalStateException("tunnel not running for service: " + service.service());
    }
    TunnelProvider provider = selectProvider(service, now);
    TunnelProviderPlugin plugin = registry.create(provider);
    try {
      TunnelEndpoint tunnel = plugin.start(service.localPort());
      requireHealthy(service.service(), tunnel.address());
      long nextGeneration = current.endpoint().generation() + 1;
      Endpoint proposal = proposal(service.service(), tunnel, now, nextGeneration);
      return new TunnelAcquisition(plugin, tunnel, proposal, now, lifetime(tunnel, now));
    } catch (RuntimeException error) {
      plugin.stop();
      throw error;
    }
  }

  /** Makes a rotated replacement the service's primary tunnel, keeping the old one retiring. */
  synchronized void promote(String service, TunnelAcquisition acquisition, Endpoint endpoint) {
    String name = requireService(service);
    ActiveTunnel current = running.get(name);
    if (current == null) {
      throw new IllegalStateException("tunnel not running for service: " + name);
    }
    running.put(
        name,
        new ActiveTunnel(
            current.service(),
            acquisition.plugin(),
            endpoint,
            acquisition.issuedAt(),
            acquisition.lifetime()));
  }

  synchronized void stopAcquisition(TunnelAcquisition acquisition) {
    Objects.requireNonNull(acquisition, "acquisition");
    acquisition.plugin().stop();
  }

  synchronized void trackRetiring(String service, long oldGeneration) {
    String name = requireService(service);
    ActiveTunnel active = running.get(name);
    if (active == null) {
      throw new IllegalStateException("tunnel not running for service: " + name);
    }
    if (active.endpoint().generation() != oldGeneration) {
      throw new IllegalStateException(
          "active generation for "
              + name
              + " is "
              + active.endpoint().generation()
              + ", not "
              + oldGeneration);
    }
    RetiredKey key = new RetiredKey(name, oldGeneration);
    if (retiring.containsKey(key)) {
      throw new IllegalStateException(
          "old tunnel already retiring for service " + name + " generation " + oldGeneration);
    }
    retiring.put(key, active.plugin());
  }

  synchronized void untrackRetiring(String service, long oldGeneration) {
    retiring.remove(new RetiredKey(requireService(service), oldGeneration));
  }

  synchronized void retire(String service, long oldGeneration) {
    TunnelProviderPlugin plugin =
        retiring.remove(new RetiredKey(requireService(service), oldGeneration));
    if (plugin != null) {
      plugin.stop();
    }
  }

  private TunnelProvider selectProvider(ManagedService service, long now) {
    ProviderSelection selection = selector.select(service.service(), service.strategy(), now);
    return selection
        .chosen()
        .orElseThrow(() ->
            new IllegalStateException(
                "no viable tunnel provider for " + service.service() + ": " + selection.reason()));
  }

  private void stopTunnels(String service) {
    ActiveTunnel active = running.remove(service);
    if (active != null) {
      active.plugin().stop();
    }
    Iterator<Map.Entry<RetiredKey, TunnelProviderPlugin>> iterator = retiring.entrySet().iterator();
    while (iterator.hasNext()) {
      Map.Entry<RetiredKey, TunnelProviderPlugin> entry = iterator.next();
      if (entry.getKey().service().equals(service)) {
        iterator.remove();
        entry.getValue().stop();
      }
    }
  }

  private void requireHealthy(String service, String address) {
    if (!healthProbe.isHealthy(address)) {
      throw new TunnelUnhealthyException(service, address);
    }
  }

  private Endpoint register(String service, TunnelEndpoint tunnel, long issuedAt) {
    long generation = endpoints.findByService(service).map(Endpoint::generation).orElse(0L) + 1;
    return endpoints.flip(proposal(service, tunnel, issuedAt, generation));
  }

  private static Endpoint proposal(
      String service, TunnelEndpoint tunnel, long issuedAt, long generation) {
    long expiresAt = tunnel.expiresAt().orElse(issuedAt + DEFAULT_ENDPOINT_LIFETIME.toMillis());
    return new Endpoint(
        service,
        PHONE_GADGET,
        tunnel.provider(),
        TunnelOwner.SUPERVISED,
        tunnel.address(),
        generation,
        issuedAt,
        expiresAt,
        EndpointHealth.HEALTHY,
        expiresAt,
        Optional.empty(),
        List.of());
  }

  private static Optional<Duration> lifetime(TunnelEndpoint tunnel, long issuedAt) {
    return tunnel
        .expiresAt()
        .map(expiresAt -> Duration.ofMillis(expiresAt - issuedAt))
        .or(() -> ProviderLifetimeTable.lifetime(tunnel.provider()));
  }

  private static String requireService(String service) {
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    return service;
  }

  private record ActiveTunnel(
      ManagedService service,
      TunnelProviderPlugin plugin,
      Endpoint endpoint,
      long issuedAt,
      Optional<Duration> lifetime) {}

  private record RetiredKey(String service, long generation) {}
}
