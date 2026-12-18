package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Starts, restarts and stops phone-managed tunnels through provider plugins and registers their
 * endpoints in the directory.
 */
public final class TunnelSupervisor {
  private static final String PHONE_GADGET = "phone";
  private static final Duration DEFAULT_ENDPOINT_LIFETIME = Duration.ofHours(24);

  private final TunnelProviderRegistry registry;
  private final ProviderSelector selector;
  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;
  private final TunnelHealthProbe healthProbe;
  private final Map<String, TunnelProviderPlugin> running = new LinkedHashMap<>();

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
    ProviderSelection selection =
        selector.select(service.service(), service.strategy(), clock.getAsLong());
    TunnelProvider provider =
        selection
            .chosen()
            .orElseThrow(() ->
                new IllegalStateException(
                    "no viable tunnel provider for "
                        + service.service()
                        + ": "
                        + selection.reason()));
    TunnelProviderPlugin plugin = registry.require(provider);
    try {
      TunnelEndpoint tunnel = plugin.start(service.localPort());
      requireHealthy(service.service(), tunnel.address());
      Endpoint registered = register(service.service(), tunnel, clock.getAsLong());
      running.put(service.service(), plugin);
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
    stopPlugin(service.service());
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
    stopPlugin(name);
    endpoints.withdrawByService(name);
  }

  /** Stops every running tunnel and withdraws its registered endpoint. */
  public synchronized void stopAll() {
    for (String service : new ArrayList<>(running.keySet())) {
      stop(service);
    }
  }

  private void stopPlugin(String service) {
    TunnelProviderPlugin plugin = running.remove(service);
    if (plugin != null) {
      plugin.stop();
    }
  }

  private void requireHealthy(String service, String address) {
    if (!healthProbe.isHealthy(address)) {
      throw new TunnelUnhealthyException(service, address);
    }
  }

  private Endpoint register(String service, TunnelEndpoint tunnel, long issuedAt) {
    long expiresAt = tunnel.expiresAt().orElse(issuedAt + DEFAULT_ENDPOINT_LIFETIME.toMillis());
    long generation = endpoints.findByService(service).map(Endpoint::generation).orElse(0L) + 1;
    Endpoint proposal =
        new Endpoint(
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
    return endpoints.flip(proposal);
  }

  private static String requireService(String service) {
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    return service;
  }
}
