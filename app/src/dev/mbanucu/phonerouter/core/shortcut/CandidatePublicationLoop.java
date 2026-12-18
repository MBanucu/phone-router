package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.TunnelSupervisor;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Drives shortcut candidate publication from the router service tick: sweeps expired candidates on
 * every tick, refreshes running managed services and phone-local registered routes at most once per
 * sync interval, and withdraws candidates when a service stops.
 */
public final class CandidatePublicationLoop {
  public static final long DEFAULT_SYNC_INTERVAL_MILLIS = 5000L;

  private final EndpointCandidatePublisher publisher;
  private final SqliteEndpointDao endpoints;
  private final SqliteRouteDao routes;
  private final TunnelSupervisor supervisor;
  private final LongSupplier clock;
  private final long syncIntervalMillis;
  private final Set<String> syncedServices = new HashSet<>();
  private long lastSyncAt;
  private boolean synced;

  public CandidatePublicationLoop(
      EndpointCandidatePublisher publisher,
      SqliteEndpointDao endpoints,
      SqliteRouteDao routes,
      TunnelSupervisor supervisor) {
    this(
        publisher,
        endpoints,
        routes,
        supervisor,
        System::currentTimeMillis,
        DEFAULT_SYNC_INTERVAL_MILLIS);
  }

  public CandidatePublicationLoop(
      EndpointCandidatePublisher publisher,
      SqliteEndpointDao endpoints,
      SqliteRouteDao routes,
      TunnelSupervisor supervisor,
      LongSupplier clock) {
    this(publisher, endpoints, routes, supervisor, clock, DEFAULT_SYNC_INTERVAL_MILLIS);
  }

  public CandidatePublicationLoop(
      EndpointCandidatePublisher publisher,
      SqliteEndpointDao endpoints,
      SqliteRouteDao routes,
      TunnelSupervisor supervisor,
      LongSupplier clock,
      long syncIntervalMillis) {
    if (publisher == null) {
      throw new IllegalArgumentException("publisher must not be null");
    }
    if (endpoints == null) {
      throw new IllegalArgumentException("endpoints must not be null");
    }
    if (routes == null) {
      throw new IllegalArgumentException("routes must not be null");
    }
    if (supervisor == null) {
      throw new IllegalArgumentException("supervisor must not be null");
    }
    if (clock == null) {
      throw new IllegalArgumentException("clock must not be null");
    }
    if (syncIntervalMillis <= 0) {
      throw new IllegalArgumentException(
          "syncIntervalMillis must be positive: " + syncIntervalMillis);
    }
    this.publisher = publisher;
    this.endpoints = endpoints;
    this.routes = routes;
    this.supervisor = supervisor;
    this.clock = clock;
    this.syncIntervalMillis = syncIntervalMillis;
    supervisor.addStopListener(this::serviceStopped);
  }

  /** Ticks with the injected clock. */
  public void tick() {
    tick(clock.getAsLong());
  }

  /** Sweeps expired candidates, enforces modes and, when due, refreshes every synced service. */
  public void tick(long now) {
    ShortcutValidation.requireNonNegative(now, "now");
    synchronized (this) {
      publisher.sweep(now);
    }
    supervisor.stopDisallowedTunnels();
    synchronized (this) {
      withdrawNeverModeExposure(now);
      if (synced && now >= lastSyncAt && now - lastSyncAt < syncIntervalMillis) {
        return;
      }
      syncTargets(now);
      lastSyncAt = now;
      synced = true;
    }
  }

  private void withdrawNeverModeExposure(long now) {
    Set<String> services = new LinkedHashSet<>(syncedServices);
    for (Endpoint endpoint : endpoints.findAll()) {
      services.add(endpoint.service());
    }
    for (ManagedService managed : supervisor.activeServices()) {
      services.add(managed.service());
    }
    for (Route route : routes.findAll()) {
      services.add(route.name());
    }
    for (String service : services) {
      if (!modeFor(service).allowsLocalExposure()) {
        syncedServices.remove(service);
        publisher.withdrawLocalExposure(service, now);
      }
    }
  }

  /**
   * Withdraws candidate offers for one service and removes its local candidates from the record.
   */
  public synchronized Optional<Endpoint> withdraw(String service, long now) {
    String serviceName = ShortcutValidation.requireService(service);
    ShortcutValidation.requireNonNegative(now, "now");
    syncedServices.remove(serviceName);
    return publisher.withdraw(serviceName, now);
  }

  private void serviceStopped(String service) {
    withdraw(service, clock.getAsLong());
  }

  private void syncTargets(long now) {
    Map<String, Integer> targets = serviceTargets();
    for (Map.Entry<String, Integer> target : targets.entrySet()) {
      publisher.sync(target.getKey(), target.getValue(), now);
    }
    for (String service : List.copyOf(syncedServices)) {
      if (!targets.containsKey(service)) {
        publisher.withdraw(service, now);
      }
    }
    syncedServices.clear();
    syncedServices.addAll(targets.keySet());
  }

  private Map<String, Integer> serviceTargets() {
    Map<String, Integer> targets = new LinkedHashMap<>();
    for (ManagedService managed : supervisor.activeServices()) {
      if (modeFor(managed.service()).allowsLocalExposure()) {
        targets.put(managed.service(), managed.localPort());
      }
    }
    for (Endpoint endpoint : endpoints.findAll()) {
      if (targets.containsKey(endpoint.service())) {
        continue;
      }
      localPortFor(endpoint.service()).ifPresent(port -> targets.put(endpoint.service(), port));
    }
    return targets;
  }

  private OptionalInt localPortFor(String service) {
    return routes
        .findByName(service)
        .filter(route -> route.status() == RouteStatus.ACTIVE)
        .filter(route -> route.shortcutMode().allowsLocalExposure())
        .flatMap(route -> LoopbackUpstream.parse(route.upstream()))
        .map(upstream -> OptionalInt.of(upstream.port()))
        .orElse(OptionalInt.empty());
  }

  private ShortcutMode modeFor(String service) {
    return routes.findByName(service).map(Route::shortcutMode).orElse(ShortcutMode.AUTO);
  }
}
