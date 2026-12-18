package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.TunnelSupervisor;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Drives shortcut candidate publication from the router service tick: sweeps expired candidates on
 * every tick, refreshes running managed services and phone-local registered routes at most once per
 * sync interval, and withdraws candidates when a service stops.
 */
public final class CandidatePublicationLoop {
  public static final long DEFAULT_SYNC_INTERVAL_MILLIS = 5000L;
  private static final Pattern LOOPBACK_IPV4 = Pattern.compile("^127(\\.\\d{1,3}){3}$");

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

  /** Sweeps expired candidates and, when due, refreshes every synced service. */
  public synchronized void tick(long now) {
    ShortcutValidation.requireNonNegative(now, "now");
    publisher.sweep(now);
    if (synced && now >= lastSyncAt && now - lastSyncAt < syncIntervalMillis) {
      return;
    }
    syncTargets(now);
    lastSyncAt = now;
    synced = true;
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
      targets.put(managed.service(), managed.localPort());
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
    Optional<Route> route = routes.findByName(service);
    if (route.isEmpty()) {
      return OptionalInt.empty();
    }
    return phoneLocalPort(route.get().upstream());
  }

  private static OptionalInt phoneLocalPort(String upstream) {
    String authority = stripScheme(upstream);
    authority = stripPathAndQuery(authority);
    int userInfoEnd = authority.lastIndexOf('@');
    if (userInfoEnd >= 0) {
      authority = authority.substring(userInfoEnd + 1);
    }
    String host;
    String portText;
    if (authority.startsWith("[")) {
      int closingBracket = authority.indexOf(']');
      if (closingBracket < 0) {
        return OptionalInt.empty();
      }
      host = authority.substring(1, closingBracket).toLowerCase(Locale.ROOT);
      int colon = authority.indexOf(':', closingBracket);
      portText = colon < 0 ? "" : authority.substring(colon + 1);
    } else {
      int colon = authority.lastIndexOf(':');
      boolean singleColon = colon >= 0 && authority.indexOf(':') == colon;
      if (singleColon) {
        host = authority.substring(0, colon).toLowerCase(Locale.ROOT);
        portText = authority.substring(colon + 1);
      } else {
        host = authority.toLowerCase(Locale.ROOT);
        portText = "";
      }
    }
    if (!isPhoneLocal(host) || portText.isEmpty()) {
      return OptionalInt.empty();
    }
    try {
      int port = Integer.parseInt(portText);
      return port >= 1 && port <= 65_535 ? OptionalInt.of(port) : OptionalInt.empty();
    } catch (NumberFormatException error) {
      return OptionalInt.empty();
    }
  }

  private static String stripScheme(String authority) {
    int schemeEnd = authority.indexOf("://");
    return schemeEnd < 0 ? authority : authority.substring(schemeEnd + 3);
  }

  private static String stripPathAndQuery(String authority) {
    for (int i = 0; i < authority.length(); i++) {
      char current = authority.charAt(i);
      if (current == '/' || current == '?' || current == '#') {
        return authority.substring(0, i);
      }
    }
    return authority;
  }

  private static boolean isPhoneLocal(String host) {
    return host.equals("localhost") || host.equals("::1") || LOOPBACK_IPV4.matcher(host).matches();
  }
}
