package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.AddressPrivacy;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.shortcut.CandidateMergeStrategy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Android-free Routes screen model: renders clickable list tiles, route detail with ranked
 * resolution candidates and a resolve preview from the shared service snapshot plus configured
 * routes.
 */
public final class RoutesViewModel {
  private static final String EMPTY_TEXT = "No routes yet";
  private static final String NO_ENDPOINT = "no endpoint";
  private static final String SEPARATOR = " \u00b7 ";
  private final CandidateMergeStrategy mergeStrategy = new CandidateMergeStrategy();

  private ServiceListSnapshot snapshot = ServiceListSnapshot.empty();

  /**
   * Replaces state from the shared service snapshot and the locally configured route list. Routes
   * configured while the directory is stopped still appear, and endpoint/generation updates from
   * the shared store replace stale rows live.
   */
  public void replace(ServiceListSnapshot updated, List<Route> configuredRoutes) {
    ServiceListSnapshot services = Objects.requireNonNull(updated, "updated");
    List<Route> routes = Objects.requireNonNull(configuredRoutes, "configuredRoutes");
    Map<String, Route> routesByName = new HashMap<>();
    for (Route route : routes) {
      routesByName.put(route.name(), route);
    }
    Map<String, ServiceListEntry> entriesByName = new HashMap<>();
    for (ServiceListEntry entry : services.entries()) {
      entriesByName.put(entry.name(), entry);
    }
    TreeSet<String> names = new TreeSet<>(routesByName.keySet());
    names.addAll(entriesByName.keySet());
    List<ServiceListEntry> entries = new ArrayList<>();
    for (String name : names) {
      ServiceListEntry entry = entriesByName.get(name);
      Optional<Route> route =
          Optional.ofNullable(routesByName.get(name))
              .or(() -> entry == null ? Optional.empty() : entry.route());
      Optional<Endpoint> endpoint = entry == null ? Optional.empty() : entry.endpoint();
      ShortcutMode mode =
          route
              .map(Route::shortcutMode)
              .orElse(entry == null ? ShortcutMode.AUTO : entry.shortcutMode());
      entries.add(new ServiceListEntry(name, endpoint, mode, route));
    }
    snapshot = new ServiceListSnapshot(entries);
  }

  public RouteListView list(long now) {
    requireClock(now);
    List<RouteListTile> tiles = new ArrayList<>();
    for (ServiceListEntry entry : snapshot.entries()) {
      tiles.add(tile(entry, now));
    }
    int count = tiles.size();
    return new RouteListView(
        tiles.isEmpty(), count + (count == 1 ? " route" : " routes"), EMPTY_TEXT, tiles);
  }

  public Optional<RouteDetailView> detail(String name, long now) {
    String routeName = requireName(name);
    requireClock(now);
    Optional<ServiceListEntry> found = find(routeName);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    ServiceListEntry entry = found.get();
    Optional<Route> route = entry.route();
    ShortcutMode mode = mode(entry);
    Optional<Endpoint> endpoint = entry.endpoint();
    RouteHealthState health = detailHealth(endpoint, now);
    return Optional.of(
        new RouteDetailView(
            entry.name(),
            subtitle(route, entry),
            route.isPresent(),
            health,
            endpointText(endpoint, mode),
            endpoint.map(value -> Long.toString(value.generation())).orElse("none"),
            provider(entry, route, endpoint),
            route.map(Route::upstream).orElse("none"),
            expiry(endpoint, now),
            candidateViews(entry, mode, endpoint, now)));
  }

  public String resolvePreview(String name, long now) {
    String routeName = requireName(name);
    requireClock(now);
    Optional<ServiceListEntry> found = find(routeName);
    if (found.isEmpty()) {
      return "Resolve: route not found";
    }
    ServiceListEntry entry = found.get();
    ShortcutMode mode = mode(entry);
    if (mode == ShortcutMode.LOCAL_ONLY) {
      return "Resolve: local-only (no public endpoint)";
    }
    Optional<Endpoint> endpoint = entry.endpoint();
    if (endpoint.isEmpty()) {
      return "Resolve: 404 (no endpoint)";
    }
    if (endpoint.get().isExpiredAt(now)) {
      return "Resolve: 404 (expired)";
    }
    RouteDetailView detail = detail(routeName, now).orElseThrow();
    return "Resolve: "
        + detail.endpoint()
        + " (generation "
        + detail.generation()
        + ", "
        + detail.candidates().size()
        + " candidates)";
  }

  private Optional<ServiceListEntry> find(String name) {
    for (ServiceListEntry entry : snapshot.entries()) {
      if (entry.name().equals(name)) {
        return Optional.of(entry);
      }
    }
    return Optional.empty();
  }

  private RouteListTile tile(ServiceListEntry entry, long now) {
    ShortcutMode mode = mode(entry);
    String path = entry.route().map(Route::publicPath).orElse("no path");
    if (mode == ShortcutMode.LOCAL_ONLY) {
      return new RouteListTile(
          entry.name(),
          RouteHealthState.LOCAL_ONLY,
          path + " \u2192 LAN shortcut \u00b7 no public endpoint");
    }
    Optional<Endpoint> endpoint = entry.endpoint();
    if (endpoint.isEmpty()) {
      String provider =
          entry
              .route()
              .map(value -> value.tunnelProvider().wireValue())
              .orElseGet(() -> fallbackProvider(entry));
      return new RouteListTile(
          entry.name(),
          RouteHealthState.NO_ENDPOINT,
          path + " \u2192 " + provider + SEPARATOR + NO_ENDPOINT);
    }
    Endpoint current = endpoint.get();
    RouteHealthState state = detailHealth(endpoint, now);
    String summary =
        path
            + " \u2192 "
            + current.provider().wireValue()
            + SEPARATOR
            + "gen "
            + current.generation()
            + SEPARATOR
            + current.endpoint();
    return new RouteListTile(entry.name(), state, summary);
  }

  private static RouteHealthState detailHealth(Optional<Endpoint> endpoint, long now) {
    if (endpoint.isEmpty()) {
      return RouteHealthState.NO_ENDPOINT;
    }
    Endpoint current = endpoint.get();
    if (current.isExpiredAt(now)) {
      return RouteHealthState.EXPIRED;
    }
    return switch (current.health()) {
      case HEALTHY -> RouteHealthState.HEALTHY;
      case UNHEALTHY -> RouteHealthState.UNHEALTHY;
      case UNKNOWN -> RouteHealthState.UNKNOWN;
    };
  }

  private static String subtitle(Optional<Route> route, ServiceListEntry entry) {
    if (route.isEmpty()) {
      return "no route config";
    }
    Route configured = route.get();
    return configured.publicPath()
        + SEPARATOR
        + protocolLabel(configured.protocol())
        + SEPARATOR
        + authLabel(configured.auth());
  }

  private static String protocolLabel(Protocol protocol) {
    return protocol.wireValue();
  }

  private static String authLabel(AuthMode auth) {
    return auth == AuthMode.PUBLIC ? "public" : "auth required";
  }

  private static String endpointText(Optional<Endpoint> endpoint, ShortcutMode mode) {
    if (mode == ShortcutMode.LOCAL_ONLY) {
      return "local-only (no public endpoint)";
    }
    return endpoint.map(Endpoint::endpoint).orElse("none");
  }

  private static String provider(
      ServiceListEntry entry, Optional<Route> route, Optional<Endpoint> endpoint) {
    if (endpoint.isPresent()) {
      Endpoint current = endpoint.get();
      return current.provider().wireValue() + " (" + ownerLabel(current.tunnelOwner()) + ")";
    }
    if (route.isPresent()) {
      Route configured = route.get();
      return configured.tunnelProvider().wireValue()
          + " ("
          + ownerLabel(configured.tunnelOwner())
          + ")";
    }
    return fallbackProvider(entry);
  }

  private static String fallbackProvider(ServiceListEntry entry) {
    return entry.endpoint().map(value -> value.provider().wireValue()).orElse("none");
  }

  private static String ownerLabel(TunnelOwner owner) {
    return switch (owner) {
      case SERVICE -> "gadget-managed";
      case SUPERVISED -> "supervised";
      case PHONE -> "phone-managed";
    };
  }

  private static String expiry(Optional<Endpoint> endpoint, long now) {
    if (endpoint.isEmpty()) {
      return "none";
    }
    Endpoint current = endpoint.get();
    if (current.isExpiredAt(now)) {
      return "expired";
    }
    return "in "
        + Countdown.remaining(current.expiresAt(), now)
        + SEPARATOR
        + "rotate in "
        + Countdown.remaining(current.leaseExpiresAt(), now);
  }

  private List<RouteCandidateView> candidateViews(
      ServiceListEntry entry, ShortcutMode mode, Optional<Endpoint> endpoint, long now) {
    if (endpoint.isEmpty()) {
      return List.of();
    }
    Endpoint current = endpoint.get();
    List<Candidate> offered = new ArrayList<>(current.candidates());
    if (mode.allowsTunnel() && !current.endpoint().isBlank()) {
      offered.add(new Candidate(CandidateKind.TUNNEL, current.endpoint(), 0L, current.expiresAt()));
    }
    List<Candidate> ranked = mergeStrategy.merge(offered, now);
    List<Candidate> visible = visibleCandidates(ranked, mode);
    List<RouteCandidateView> views = new ArrayList<>();
    int rank = 1;
    for (Candidate candidate : visible) {
      views.add(new RouteCandidateView(rank++, kindLabel(candidate.kind()), candidate.address()));
    }
    return views;
  }

  private static List<Candidate> visibleCandidates(List<Candidate> ranked, ShortcutMode mode) {
    if (mode == ShortcutMode.NEVER) {
      return AddressPrivacy.withoutLocalCandidates(ranked);
    }
    if (mode == ShortcutMode.LOCAL_ONLY) {
      List<Candidate> local = new ArrayList<>();
      for (Candidate candidate : ranked) {
        if (candidate.kind().isLocal()) {
          local.add(candidate);
        }
      }
      return local;
    }
    return ranked;
  }

  private static String kindLabel(CandidateKind kind) {
    return switch (kind) {
      case LOOPBACK -> "loopback";
      case LAN -> "LAN";
      case HOTSPOT -> "hotspot LAN";
      case USB -> "USB";
      case OVERLAY -> "overlay";
      case TUNNEL -> "tunnel";
      case PROXY_FALLBACK -> "proxy fallback";
    };
  }

  private static ShortcutMode mode(ServiceListEntry entry) {
    return entry.route().map(Route::shortcutMode).orElse(entry.shortcutMode());
  }

  private static void requireClock(long now) {
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
  }

  private static String requireName(String name) {
    String value = Objects.requireNonNull(name, "name").strip();
    if (value.isEmpty()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    return value;
  }
}
