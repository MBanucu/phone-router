package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Starts, restarts, rotates, fails over and stops phone-managed tunnels through provider plugins
 * and registers their endpoints in the directory.
 *
 * <p>Lock discipline: the intrinsic supervisor monitor guards only short in-memory state
 * transitions (maps, generations, pending-operation tokens) and endpoint registry flips. It is
 * never held while spawning a tunnel process, waiting for its startup, probing its health, or
 * stopping a plugin, so a slow provider cannot block rotation, failover or admin operations for
 * other services.
 */
public final class TunnelSupervisor {
  private static final Logger LOGGER = Logger.getLogger(TunnelSupervisor.class.getName());
  private static final String PHONE_GADGET = "phone";
  private static final Duration DEFAULT_ENDPOINT_LIFETIME = Duration.ofHours(24);
  private static final long RENEW_BEFORE_MILLIS = DEFAULT_ENDPOINT_LIFETIME.toMillis() / 2;

  private final TunnelProviderRegistry registry;
  private final ProviderSelector selector;
  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;
  private final TunnelHealthProbe healthProbe;
  private final Consumer<String> stopNotifier;
  private final Function<String, ShortcutMode> shortcutModes;
  private final Map<String, ActiveTunnel> running = new LinkedHashMap<>();
  private final Map<String, ManagedService> pendingNetworkRestarts = new LinkedHashMap<>();
  private final Map<RetiredKey, TunnelProviderPlugin> retiring = new ConcurrentHashMap<>();
  private final List<Consumer<String>> stopListeners = new ArrayList<>();
  private final List<BiConsumer<String, String>> failureListeners = new CopyOnWriteArrayList<>();
  private final Set<String> pending = new HashSet<>();
  private final Map<String, Long> epochs = new HashMap<>();
  private Thread monitorThread;
  private boolean monitoring;

  public TunnelSupervisor(
      TunnelProviderRegistry registry, ProviderSelector selector, SqliteEndpointDao endpoints) {
    this(registry, selector, endpoints, System::currentTimeMillis);
  }

  public TunnelSupervisor(
      TunnelProviderRegistry registry,
      ProviderSelector selector,
      SqliteEndpointDao endpoints,
      LongSupplier clock) {
    this(registry, selector, endpoints, clock, HealthProbeTunnelProbe.production());
  }

  public TunnelSupervisor(
      TunnelProviderRegistry registry,
      ProviderSelector selector,
      SqliteEndpointDao endpoints,
      LongSupplier clock,
      TunnelHealthProbe healthProbe) {
    this(registry, selector, endpoints, clock, healthProbe, service -> {});
  }

  public TunnelSupervisor(
      TunnelProviderRegistry registry,
      ProviderSelector selector,
      SqliteEndpointDao endpoints,
      LongSupplier clock,
      TunnelHealthProbe healthProbe,
      Consumer<String> stopNotifier) {
    this(
        registry,
        selector,
        endpoints,
        clock,
        healthProbe,
        stopNotifier,
        service -> ShortcutMode.AUTO);
  }

  public TunnelSupervisor(
      TunnelProviderRegistry registry,
      ProviderSelector selector,
      SqliteEndpointDao endpoints,
      LongSupplier clock,
      TunnelHealthProbe healthProbe,
      Consumer<String> stopNotifier,
      Function<String, ShortcutMode> shortcutModes) {
    this.registry = Objects.requireNonNull(registry, "registry");
    this.selector = Objects.requireNonNull(selector, "selector");
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.healthProbe = Objects.requireNonNull(healthProbe, "healthProbe");
    this.stopNotifier = Objects.requireNonNull(stopNotifier, "stopNotifier");
    this.shortcutModes = Objects.requireNonNull(shortcutModes, "shortcutModes");
  }

  /** Health probe used by pre-flip tunnel checks. */
  public TunnelHealthProbe healthProbe() {
    return healthProbe;
  }

  /** Selects a provider, starts its tunnel for the configured port and registers the endpoint. */
  public Endpoint start(ManagedService service) {
    Objects.requireNonNull(service, "service");
    String name = service.service();
    requireTunnelAllowed(name);
    long now = clock.getAsLong();
    long token = beginPending(name);
    try {
      ProviderSelection selection = selector.select(name, service.strategy(), now);
      List<TunnelProvider> viable = selection.viableProviders();
      if (viable.isEmpty()) {
        throw new IllegalStateException(
            "no viable tunnel provider for " + name + ": " + selection.reason());
      }
      return startViable(service, viable, now, token);
    } catch (RuntimeException error) {
      if (!(error instanceof OperationCancelled)) {
        notifyFailure(name, "tunnel-start");
      }
      throw error;
    } finally {
      finishPending(name, token);
    }
  }

  /** Tries each viable provider in order until one starts and passes the health check. */
  private Endpoint startViable(
      ManagedService service, List<TunnelProvider> viable, long now, long token) {
    String name = service.service();
    List<String> failures = new ArrayList<>();
    RuntimeException lastFailure = null;
    for (TunnelProvider provider : viable) {
      if (!isCurrent(name, token)) {
        throw new OperationCancelled(name);
      }
      TunnelProviderPlugin plugin = null;
      try {
        plugin = registry.create(provider, service.strategy().constraints().protocol());
        TunnelEndpoint tunnel = plugin.start(service.localPort());
        requireHealthy(name, tunnel.address());
        return commitStart(service, plugin, tunnel, now, token);
      } catch (OperationCancelled cancelled) {
        stopAfterFailure(plugin, cancelled);
        throw cancelled;
      } catch (RuntimeException error) {
        stopAfterFailure(plugin, error);
        failures.add(provider.wireValue() + " (" + error.getMessage() + ")");
        lastFailure = error;
      }
    }
    if (failures.size() == 1 && lastFailure != null) {
      throw lastFailure;
    }
    throw new IllegalStateException(
        "all tunnel providers failed for " + name + ": " + String.join(", ", failures),
        lastFailure);
  }

  private Endpoint commitStart(
      ManagedService service,
      TunnelProviderPlugin plugin,
      TunnelEndpoint tunnel,
      long now,
      long token) {
    synchronized (this) {
      if (!isCurrentLocked(service.service(), token)) {
        throw new OperationCancelled(service.service());
      }
      Endpoint registered = register(service.service(), tunnel, now);
      running.put(
          service.service(),
          new ActiveTunnel(service, plugin, registered, now, lifetime(tunnel, now)));
      return registered;
    }
  }

  /**
   * Replaces a service's tunnel after a config change: stops the running plugin first, keeps the
   * old endpoint row so the new registration advances the generation, and withdraws the endpoint if
   * the replacement fails to start.
   */
  public Endpoint restart(ManagedService service) {
    Objects.requireNonNull(service, "service");
    requireTunnelAllowed(service.service());
    return restartDetached(service, detachTunnels(service.service()));
  }

  private Endpoint restartDetached(
      ManagedService service, List<TunnelProviderPlugin> detachedPlugins) {
    stopPlugins(detachedPlugins);
    try {
      return start(service);
    } catch (RuntimeException error) {
      endpoints.withdrawByService(service.service());
      throw error;
    }
  }

  /**
   * Re-probes every running tunnel after a network change and restarts only unhealthy ones through
   * the normal provider selection, which re-registers their endpoints; healthy tunnels stay
   * untouched. Continues past individual failures and rethrows the first failure afterwards.
   */
  public List<Endpoint> reprobeAndRestartUnhealthy() {
    List<TunnelProbe> probes = new ArrayList<>();
    List<ManagedService> retries;
    synchronized (this) {
      for (Map.Entry<String, ActiveTunnel> entry : running.entrySet()) {
        ActiveTunnel active = entry.getValue();
        probes.add(
            new TunnelProbe(
                entry.getKey(),
                active.service(),
                active.plugin(),
                active.endpoint().generation(),
                active.endpoint().endpoint()));
      }
      retries = List.copyOf(pendingNetworkRestarts.values());
    }
    List<Endpoint> restarted = new ArrayList<>();
    RuntimeException firstFailure = null;
    for (TunnelProbe probe : probes) {
      if (!requiresRestart(probe)) {
        continue;
      }
      try {
        requireTunnelAllowed(probe.service().service());
      } catch (RuntimeException error) {
        clearPendingNetworkRestart(probe.serviceName());
        firstFailure = collectFailure(firstFailure, error);
        continue;
      }
      try {
        List<TunnelProviderPlugin> detached;
        synchronized (this) {
          ActiveTunnel active = running.get(probe.serviceName());
          if (active == null
              || active.plugin() != probe.plugin()
              || active.endpoint().generation() != probe.generation()) {
            continue;
          }
          detached = detachTunnels(probe.serviceName());
        }
        restarted.add(restartDetached(probe.service(), detached));
        clearPendingNetworkRestart(probe.serviceName());
      } catch (RuntimeException error) {
        if (!(error instanceof OperationCancelled)) {
          keepPendingNetworkRestart(probe.service());
        }
        firstFailure = collectFailure(firstFailure, error);
      }
    }
    for (ManagedService service : retries) {
      if (!stillPendingNetworkRestart(service.service())) {
        continue;
      }
      try {
        requireTunnelAllowed(service.service());
      } catch (RuntimeException error) {
        clearPendingNetworkRestart(service.service());
        firstFailure = collectFailure(firstFailure, error);
        continue;
      }
      try {
        restarted.add(start(service));
        clearPendingNetworkRestart(service.service());
      } catch (RuntimeException error) {
        if (!(error instanceof OperationCancelled)) {
          keepPendingNetworkRestart(service);
        }
        firstFailure = collectFailure(firstFailure, error);
      }
    }
    if (firstFailure != null) {
      throw firstFailure;
    }
    return List.copyOf(restarted);
  }

  private synchronized void keepPendingNetworkRestart(ManagedService service) {
    pendingNetworkRestarts.put(service.service(), service);
  }

  private synchronized void clearPendingNetworkRestart(String service) {
    pendingNetworkRestarts.remove(service);
  }

  private synchronized boolean stillPendingNetworkRestart(String service) {
    return pendingNetworkRestarts.containsKey(service)
        && !running.containsKey(service)
        && !pending.contains(service);
  }

  private static RuntimeException collectFailure(
      RuntimeException firstFailure, RuntimeException error) {
    if (firstFailure == null) {
      return error;
    }
    firstFailure.addSuppressed(error);
    return firstFailure;
  }

  private boolean requiresRestart(TunnelProbe probe) {
    if (probe.plugin().health() == EndpointHealth.UNHEALTHY) {
      return true;
    }
    try {
      return !healthProbe.isHealthy(probe.service().service(), probe.address());
    } catch (RuntimeException error) {
      LOGGER.log(
          Level.WARNING, "network-change probe failed for " + probe.service().service(), error);
      return true;
    }
  }

  /**
   * Fails a running service over to the next viable provider: the failed provider is skipped, the
   * new endpoint is flipped under the same stable service name with the next generation, and the
   * endpoint is withdrawn when no provider can replace the dead tunnel.
   */
  public Endpoint failover(String service) {
    String name = requireService(service);
    requireTunnelAllowed(name);
    long now = clock.getAsLong();
    ManagedService config;
    TunnelProvider failed;
    long token;
    synchronized (this) {
      ActiveTunnel current = running.get(name);
      if (current == null) {
        throw new IllegalStateException("no running tunnel for service: " + name);
      }
      if (pending.contains(name)) {
        throw new IllegalStateException(
            "tunnel operation already in progress for service: " + name);
      }
      config = current.service();
      failed = current.plugin().id();
      token = beginPendingLocked(name);
    }
    try {
      ProviderSelection selection;
      List<TunnelProviderPlugin> oldPlugins;
      synchronized (this) {
        if (!isCurrentLocked(name, token)) {
          throw new OperationCancelled(name);
        }
        selection = selector.select(name, config.strategy(), now, Set.of(failed));
        oldPlugins = detachRunningLocked(name);
      }
      List<TunnelProvider> viable = selection.viableProviders();
      stopPlugins(oldPlugins);
      if (viable.isEmpty()) {
        withdrawIfCurrent(name, token);
        notifyFailure(name, "tunnel-failover");
        throw new IllegalStateException(
            "no failover tunnel provider for " + name + ": " + selection.reason());
      }
      try {
        return startViable(config, viable, now, token);
      } catch (RuntimeException error) {
        withdrawIfCurrent(name, token);
        notifyFailure(name, "tunnel-failover");
        throw error;
      }
    } finally {
      finishPending(name, token);
    }
  }

  /**
   * Fails over every running service whose tunnel plugin reports unhealthy; returns the replaced
   * endpoints and rethrows the first failure after processing all unhealthy services.
   */
  public List<Endpoint> failoverUnhealthy() {
    List<String> unhealthy = new ArrayList<>();
    synchronized (this) {
      for (Map.Entry<String, ActiveTunnel> entry : running.entrySet()) {
        if (entry.getValue().plugin().health() == EndpointHealth.UNHEALTHY) {
          unhealthy.add(entry.getKey());
        }
      }
    }
    List<Endpoint> replaced = new ArrayList<>();
    RuntimeException firstFailure = null;
    for (String service : unhealthy) {
      try {
        replaced.add(failover(service));
      } catch (RuntimeException error) {
        if (firstFailure == null) {
          firstFailure = error;
        } else {
          firstFailure.addSuppressed(error);
        }
      }
    }
    if (firstFailure != null) {
      throw firstFailure;
    }
    return List.copyOf(replaced);
  }

  /** Starts the daemon monitor that fails over running tunnels whose plugin turns unhealthy. */
  public synchronized void startMonitoring(Duration interval) {
    if (interval == null || interval.toMillis() <= 0) {
      throw new IllegalArgumentException("interval must be positive: " + interval);
    }
    if (monitoring) {
      return;
    }
    monitoring = true;
    monitorThread = new Thread(() -> monitor(interval), "tunnel-failover-monitor");
    monitorThread.setDaemon(true);
    monitorThread.start();
  }

  /** Stops the health monitor; safe to call when it was never started. */
  public synchronized void stopMonitoring() {
    monitoring = false;
    if (monitorThread != null) {
      monitorThread.interrupt();
      monitorThread = null;
    }
  }

  /** Registers a callback invoked after a service's tunnel and endpoint are stopped. */
  public synchronized void addStopListener(Consumer<String> listener) {
    if (listener == null) {
      throw new IllegalArgumentException("listener must not be null");
    }
    stopListeners.add(listener);
  }

  /** Registers a callback invoked when a start or failover attempt fails (service, safe code). */
  public void addFailureListener(BiConsumer<String, String> listener) {
    if (listener == null) {
      throw new IllegalArgumentException("listener must not be null");
    }
    failureListeners.add(listener);
  }

  private void notifyFailure(String service, String reason) {
    for (BiConsumer<String, String> listener : failureListeners) {
      try {
        listener.accept(service, reason);
      } catch (RuntimeException error) {
        LOGGER.log(Level.WARNING, "tunnel failure listener failed for " + service, error);
      }
    }
  }

  /** Stops the service's running tunnel (if any) and withdraws its registered endpoint. */
  public void stop(String service) {
    String name = requireService(service);
    List<TunnelProviderPlugin> plugins;
    List<Consumer<String>> listeners;
    synchronized (this) {
      stopNotifier.accept(name);
      pendingNetworkRestarts.remove(name);
      plugins = detachTunnels(name);
      listeners = List.copyOf(stopListeners);
    }
    try {
      stopPlugins(plugins);
    } finally {
      endpoints.withdrawByService(name);
      for (Consumer<String> listener : listeners) {
        listener.accept(name);
      }
    }
  }

  /** Stops every running tunnel, withdraws its endpoint and returns the stopped services. */
  public List<String> stopAll() {
    Set<String> services = new LinkedHashSet<>();
    synchronized (this) {
      services.addAll(running.keySet());
      services.addAll(pendingNetworkRestarts.keySet());
      for (RetiredKey key : retiring.keySet()) {
        services.add(key.service());
      }
      services.addAll(pending);
    }
    RuntimeException firstFailure = null;
    for (String service : services) {
      try {
        stop(service);
      } catch (RuntimeException error) {
        if (firstFailure == null) {
          firstFailure = error;
        } else {
          firstFailure.addSuppressed(error);
        }
      }
    }
    if (firstFailure != null) {
      throw firstFailure;
    }
    return List.copyOf(services);
  }

  /** Configurations of all currently running managed tunnels, in start order. */
  public List<ManagedService> activeServices() {
    synchronized (this) {
      return running.values().stream().map(ActiveTunnel::service).toList();
    }
  }

  /** Stops every running tunnel whose route shortcutMode forbids tunnels; returns stop count. */
  public int stopDisallowedTunnels() {
    List<String> active;
    synchronized (this) {
      active = List.copyOf(running.keySet());
    }
    List<String> disallowed = new ArrayList<>();
    for (String service : active) {
      ShortcutMode mode = shortcutModes.apply(service);
      if (mode == null || !mode.allowsTunnel()) {
        disallowed.add(service);
      }
    }
    for (String service : disallowed) {
      stop(service);
    }
    return disallowed.size();
  }

  /**
   * Epoch-millis instant at which a service's tunnel should rotate, or empty without a lifetime.
   */
  public Optional<Long> rotationDueAt(String service) {
    String name = requireService(service);
    synchronized (this) {
      ActiveTunnel active = running.get(name);
      if (active == null) {
        return Optional.empty();
      }
      return active
          .lifetime()
          .map(lifetime -> ProviderLifetimeTable.acquireAt(active.issuedAt(), lifetime));
    }
  }

  /** Current registry endpoint of a running managed tunnel. */
  public Optional<Endpoint> activeEndpoint(String service) {
    String name = requireService(service);
    synchronized (this) {
      ActiveTunnel active = running.get(name);
      return active == null ? Optional.empty() : Optional.of(active.endpoint());
    }
  }

  /**
   * Renews the fabricated lease/expiry of running tunnels without a fixed provider lifetime before
   * it expires; returns the number renewed.
   */
  public int renewLeases(long now) {
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
    List<LeaseCandidate> candidates = new ArrayList<>();
    synchronized (this) {
      for (Map.Entry<String, ActiveTunnel> entry : running.entrySet()) {
        ActiveTunnel active = entry.getValue();
        if (active.lifetime().isPresent()) {
          continue;
        }
        Endpoint endpoint = active.endpoint();
        boolean leaseNearExpiry = endpoint.leaseExpiresAt() - now <= RENEW_BEFORE_MILLIS;
        boolean expiryNearExpiry = endpoint.expiresAt() - now <= RENEW_BEFORE_MILLIS;
        if (!leaseNearExpiry && !expiryNearExpiry) {
          continue;
        }
        if (active.plugin().health() == EndpointHealth.UNHEALTHY) {
          continue;
        }
        candidates.add(new LeaseCandidate(entry.getKey(), active.plugin(), endpoint.generation()));
      }
    }
    int renewedCount = 0;
    for (LeaseCandidate candidate : candidates) {
      long expiresAt = now + DEFAULT_ENDPOINT_LIFETIME.toMillis();
      Optional<Endpoint> renewed =
          endpoints.renewSupervisedLease(
              candidate.service(), candidate.generation(), now, expiresAt);
      if (renewed.isEmpty()) {
        continue;
      }
      synchronized (this) {
        ActiveTunnel current = running.get(candidate.service());
        if (current != null
            && current.plugin() == candidate.plugin()
            && current.endpoint().generation() == candidate.generation()) {
          running.put(
              candidate.service(),
              new ActiveTunnel(
                  current.service(),
                  current.plugin(),
                  renewed.get(),
                  current.issuedAt(),
                  current.lifetime()));
          renewedCount++;
        }
      }
    }
    return renewedCount;
  }

  synchronized ManagedService requireActiveService(String service) {
    String name = requireService(service);
    ActiveTunnel active = running.get(name);
    if (active == null) {
      throw new IllegalStateException("tunnel not running for service: " + name);
    }
    return active.service();
  }

  synchronized Optional<RotationTarget> findRotationTarget(String service) {
    String name = requireService(service);
    ActiveTunnel active = running.get(name);
    if (active == null) {
      return Optional.empty();
    }
    return Optional.of(new RotationTarget(active.service(), active.plugin(), active.endpoint()));
  }

  /** Starts a healthy replacement tunnel without touching the current primary. */
  TunnelAcquisition acquireReplacement(RotationTarget target, long now) {
    Objects.requireNonNull(target, "target");
    ManagedService service = target.service();
    requireTunnelAllowed(service.service());
    TunnelProvider provider = selectProvider(service, now);
    TunnelProviderPlugin plugin =
        registry.create(provider, service.strategy().constraints().protocol());
    try {
      TunnelEndpoint tunnel = plugin.start(service.localPort());
      requireHealthy(service.service(), tunnel.address());
      long nextGeneration = target.endpoint().generation() + 1;
      Endpoint proposal = proposal(service.service(), tunnel, now, nextGeneration);
      return new TunnelAcquisition(plugin, tunnel, proposal, now, lifetime(tunnel, now));
    } catch (RuntimeException error) {
      stopAfterFailure(plugin, error);
      throw error;
    }
  }

  /** Makes a rotated replacement the service's primary tunnel, keeping the old one retiring. */
  synchronized void promote(
      String service,
      TunnelAcquisition acquisition,
      Endpoint endpoint,
      TunnelProviderPlugin expectedPlugin) {
    String name = requireService(service);
    ActiveTunnel current = running.get(name);
    if (current == null) {
      throw new IllegalStateException("tunnel not running for service: " + name);
    }
    if (current.plugin() != expectedPlugin) {
      throw new IllegalStateException("service changed while rotating: " + name);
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

  void stopAcquisition(TunnelAcquisition acquisition, RuntimeException failure) {
    Objects.requireNonNull(acquisition, "acquisition");
    stopAfterFailure(acquisition.plugin(), failure);
  }

  synchronized void trackRetiring(
      String service, long oldGeneration, TunnelProviderPlugin expectedPlugin) {
    String name = requireService(service);
    ActiveTunnel active = running.get(name);
    if (active == null) {
      throw new IllegalStateException("tunnel not running for service: " + name);
    }
    if (active.endpoint().generation() != oldGeneration || active.plugin() != expectedPlugin) {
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

  void untrackRetiring(String service, long oldGeneration) {
    retiring.remove(new RetiredKey(requireService(service), oldGeneration));
  }

  void retire(String service, long oldGeneration) {
    TunnelProviderPlugin plugin =
        retiring.remove(new RetiredKey(requireService(service), oldGeneration));
    if (plugin != null) {
      plugin.stop();
    }
  }

  private long beginPending(String service) {
    synchronized (this) {
      if (running.containsKey(service) || pending.contains(service)) {
        throw new IllegalStateException("tunnel already running for service: " + service);
      }
      return beginPendingLocked(service);
    }
  }

  private long beginPendingLocked(String service) {
    long token = epochs.getOrDefault(service, 0L) + 1;
    epochs.put(service, token);
    pendingNetworkRestarts.remove(service);
    pending.add(service);
    return token;
  }

  private boolean isCurrent(String service, long token) {
    synchronized (this) {
      return isCurrentLocked(service, token);
    }
  }

  private boolean isCurrentLocked(String service, long token) {
    return pending.contains(service) && epochs.getOrDefault(service, 0L) == token;
  }

  private void withdrawIfCurrent(String service, long token) {
    synchronized (this) {
      if (isCurrentLocked(service, token)) {
        endpoints.withdrawByService(service);
      }
    }
  }

  private void finishPending(String service, long token) {
    synchronized (this) {
      if (isCurrentLocked(service, token)) {
        pending.remove(service);
      }
    }
  }

  private static void cancelPendingLocked(
      String service, Map<String, Long> epochs, Set<String> pending) {
    epochs.put(service, epochs.getOrDefault(service, 0L) + 1);
    pending.remove(service);
  }

  private List<TunnelProviderPlugin> detachTunnels(String service) {
    synchronized (this) {
      cancelPendingLocked(service, epochs, pending);
      return detachRunningLocked(service);
    }
  }

  private List<TunnelProviderPlugin> detachRunningLocked(String service) {
    List<TunnelProviderPlugin> detached = new ArrayList<>();
    ActiveTunnel active = running.remove(service);
    if (active != null) {
      detached.add(active.plugin());
    }
    Iterator<Map.Entry<RetiredKey, TunnelProviderPlugin>> iterator = retiring.entrySet().iterator();
    while (iterator.hasNext()) {
      Map.Entry<RetiredKey, TunnelProviderPlugin> entry = iterator.next();
      if (entry.getKey().service().equals(service)) {
        iterator.remove();
        detached.add(entry.getValue());
      }
    }
    return detached;
  }

  private static void stopPlugins(List<TunnelProviderPlugin> plugins) {
    RuntimeException firstFailure = null;
    for (TunnelProviderPlugin plugin : plugins) {
      try {
        plugin.stop();
      } catch (RuntimeException error) {
        if (firstFailure == null) {
          firstFailure = error;
        } else {
          firstFailure.addSuppressed(error);
        }
      }
    }
    if (firstFailure != null) {
      throw firstFailure;
    }
  }

  private static void stopAfterFailure(TunnelProviderPlugin plugin, RuntimeException failure) {
    if (plugin == null) {
      return;
    }
    try {
      plugin.stop();
    } catch (RuntimeException stopError) {
      failure.addSuppressed(stopError);
    }
  }

  private void monitor(Duration interval) {
    while (true) {
      try {
        Thread.sleep(interval.toMillis());
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
        return;
      }
      synchronized (this) {
        if (!monitoring) {
          return;
        }
      }
      try {
        failoverUnhealthy();
      } catch (RuntimeException error) {
        // Failover already withdrew the dead endpoint; keep watching the other services.
      }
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

  private void requireHealthy(String service, String address) {
    if (!healthProbe.isHealthy(service, address)) {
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

  private void requireTunnelAllowed(String service) {
    ShortcutMode mode = shortcutModes.apply(service);
    if (mode == null || !mode.allowsTunnel()) {
      String modeName = mode == null ? "unknown" : mode.wireValue();
      throw new IllegalStateException(
          "shortcutMode " + modeName + " forbids tunnel for service: " + service);
    }
  }

  private static String requireService(String service) {
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    return service;
  }

  record RotationTarget(ManagedService service, TunnelProviderPlugin plugin, Endpoint endpoint) {}

  private record TunnelProbe(
      String serviceName,
      ManagedService service,
      TunnelProviderPlugin plugin,
      long generation,
      String address) {}

  private record LeaseCandidate(String service, TunnelProviderPlugin plugin, long generation) {}

  private record ActiveTunnel(
      ManagedService service,
      TunnelProviderPlugin plugin,
      Endpoint endpoint,
      long issuedAt,
      Optional<Duration> lifetime) {}

  private record RetiredKey(String service, long generation) {}

  private static final class OperationCancelled extends RuntimeException {
    OperationCancelled(String service) {
      super("tunnel operation cancelled for service: " + service);
    }
  }
}
