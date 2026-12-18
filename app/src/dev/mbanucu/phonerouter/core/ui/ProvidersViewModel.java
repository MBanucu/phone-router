package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.tunnel.TunnelAuth;
import dev.mbanucu.phonerouter.core.tunnel.TunnelCapabilities;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Android-free Providers screen model: clickable provider tiles with per-provider quota/usage and a
 * detail page with overview, serving routes, observed health history and configuration.
 */
public final class ProvidersViewModel {
  private static final String EMPTY_TEXT = "No tunnel providers";
  private static final String SEPARATOR = " \u00b7 ";
  private static final String NGROK = "ngrok";
  private static final int MAX_HEALTH_HISTORY = 10;

  private ProviderQuotaSnapshot quota = ProviderQuotaSnapshot.empty();
  private ServiceListSnapshot services = ServiceListSnapshot.empty();
  private NgrokQuotaMeter ngrokQuota =
      NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
  private boolean running;
  private long lastNow;
  private final Map<String, EndpointHealth> lastHealth = new HashMap<>();
  private final Map<String, List<ProviderHealthEvent>> healthHistory = new HashMap<>();

  /** Replaces shared state and records provider health transitions seen while observing. */
  public void replace(AppStateSnapshot snapshot, long now) {
    Objects.requireNonNull(snapshot, "snapshot");
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
    recordHealthHistory(snapshot.quota(), now);
    quota = snapshot.quota();
    services = snapshot.services();
    ngrokQuota = snapshot.ngrokQuota();
    running = snapshot.running();
    lastNow = now;
  }

  public ProviderListView list() {
    List<ProviderListTile> tiles = new ArrayList<>();
    tiles.add(ngrokTile(findNgrokEntry().orElse(null)));
    for (ProviderQuotaEntry entry : quota.entries()) {
      if (isNgrokProvider(entry.provider())) {
        continue;
      }
      tiles.add(tile(entry));
    }
    int count = tiles.size();
    return new ProviderListView(
        tiles.isEmpty(), count + (count == 1 ? " provider" : " providers"), EMPTY_TEXT, tiles);
  }

  public Optional<ProviderDetailView> detail(String provider) {
    String required = requireName(provider);
    boolean ngrok = isNgrokProvider(required);
    Optional<ProviderQuotaEntry> found = ngrok ? findNgrokEntry() : findEntry(required);
    if (!ngrok && found.isEmpty()) {
      return Optional.empty();
    }
    String canonical = ngrok ? NGROK : required;
    return Optional.of(
        ngrok
            ? ngrokDetail(canonical, found.orElse(null))
            : tunnelDetail(canonical, found.orElseThrow()));
  }

  private void recordHealthHistory(ProviderQuotaSnapshot updated, long now) {
    for (ProviderQuotaEntry entry : updated.entries()) {
      String key = canonicalProvider(entry.provider());
      EndpointHealth previous = lastHealth.put(key, entry.health());
      if (previous != null && previous != entry.health()) {
        List<ProviderHealthEvent> events =
            new ArrayList<>(healthHistory.getOrDefault(key, List.of()));
        events.add(0, new ProviderHealthEvent(now, entry.health()));
        while (events.size() > MAX_HEALTH_HISTORY) {
          events.remove(events.size() - 1);
        }
        healthHistory.put(key, List.copyOf(events));
      }
    }
  }

  private ProviderListTile ngrokTile(ProviderQuotaEntry entry) {
    NgrokQuotaViewModel meter = ngrokView();
    return new ProviderListTile(
        NGROK,
        "ngrok",
        controlState(entry),
        "control plane",
        "stable dev domain" + SEPARATOR + "resolve + redirect only",
        meter.compactUsage(),
        meter.requestPermille(),
        true);
  }

  private ProviderListTile tile(ProviderQuotaEntry entry) {
    Optional<TunnelCapabilities> capabilities = entry.capabilities();
    return new ProviderListTile(
        entry.provider(),
        displayTitle(entry.provider()),
        poolState(entry),
        capabilities.isPresent() ? "tunnel pool" : "unregistered",
        summary(entry),
        usage(entry.activeServices()),
        0,
        false);
  }

  private ProviderDetailView tunnelDetail(String provider, ProviderQuotaEntry entry) {
    Optional<TunnelCapabilities> capabilities = entry.capabilities();
    ProviderPoolState state = poolState(entry);
    String title = displayTitle(provider);
    String role = capabilities.isPresent() ? "Ephemeral tunnel" : "Unregistered provider";
    ProviderRoutes routes = collectRoutes(provider);
    List<ProviderInfoRow> overview =
        List.of(
            new ProviderInfoRow("Role", role),
            new ProviderInfoRow("Protocols", protocolsLabel(capabilities)),
            new ProviderInfoRow("Endpoint lifetime", lifetimeLabel(capabilities)),
            new ProviderInfoRow("Account", accountLabel(capabilities)),
            new ProviderInfoRow(
                "Hostname",
                routes.lastHostname().isEmpty() ? "none observed" : routes.lastHostname()));
    List<ProviderInfoRow> quotaUsage =
        List.of(
            new ProviderInfoRow("Active endpoints", Integer.toString(entry.activeServices())),
            new ProviderInfoRow("Quota", "unknown"),
            new ProviderInfoRow(
                "Quota notes",
                capabilities
                    .map(TunnelCapabilities::quotaNotes)
                    .orElse("no capability descriptor")));
    List<ProviderInfoRow> healthSelection =
        List.of(
            new ProviderInfoRow("Current health", entry.health().wireValue()),
            new ProviderInfoRow("Auto-selection", autoSelection(state)),
            new ProviderInfoRow(
                "Failure mode",
                state == ProviderPoolState.DEGRADED
                    ? "provider reports unhealthy; selector skips it"
                    : "none observed"));
    List<ProviderInfoRow> configuration =
        List.of(
            new ProviderInfoRow(
                "Default for",
                routes.configuredRoutes().isEmpty()
                    ? "none"
                    : String.join(
                        ", ",
                        routes.configuredRoutes().stream().map(ProviderRouteView::name).toList())),
            new ProviderInfoRow(
                "Retry",
                state == ProviderPoolState.DEGRADED
                    ? "paused; re-probe before re-selecting"
                    : "automatic rotation follows provider lifetime"),
            new ProviderInfoRow("Quota source", "not tracked (per-provider quota unknown)"));
    return new ProviderDetailView(
        provider,
        title,
        state,
        (capabilities.isPresent() ? "ephemeral tunnel" : "unregistered provider")
            + SEPARATOR
            + entry.activeServices()
            + " active",
        degradedNotice(title, state),
        0,
        false,
        overview,
        quotaUsage,
        routes.serving(),
        history(provider),
        healthSelection,
        routes.configuredRoutes(),
        configuration,
        routes.lastHostname(),
        routes.relatedServices());
  }

  private ProviderDetailView ngrokDetail(String provider, ProviderQuotaEntry entry) {
    NgrokQuotaViewModel meter = ngrokView();
    ProviderPoolState state = controlState(entry);
    ProviderRoutes routes = collectRoutes(provider);
    List<ProviderInfoRow> overview =
        List.of(
            new ProviderInfoRow("Role", "Control plane (directory reachability)"),
            new ProviderInfoRow("Protocols", "Resolve + redirect control plane"),
            new ProviderInfoRow("Endpoint lifetime", "External ngrok agent"),
            new ProviderInfoRow(
                "Account", ngrokQuota.accountUsage().isPresent() ? "ngrok account" : "local count"),
            new ProviderInfoRow("Hostname", "configured directory domain"));
    List<ProviderInfoRow> quotaUsage =
        List.of(
            new ProviderInfoRow("Scope", "Control plane resolve + redirect (same as Status meter)"),
            new ProviderInfoRow("Source", meter.sourceLabel()),
            new ProviderInfoRow("Requests", meter.requestText()),
            new ProviderInfoRow("Bytes", meter.byteText()),
            new ProviderInfoRow("TCP", meter.tcpText()),
            new ProviderInfoRow("Status", meter.statusText()));
    List<ProviderInfoRow> healthSelection =
        List.of(
            new ProviderInfoRow(
                "Current health",
                entry == null ? EndpointHealth.UNKNOWN.wireValue() : entry.health().wireValue()),
            new ProviderInfoRow(
                "Auto-selection",
                state == ProviderPoolState.DEGRADED
                    ? "paused until health recovers"
                    : "external ngrok agent (control plane)"),
            new ProviderInfoRow(
                "Failure mode",
                state == ProviderPoolState.DEGRADED
                    ? "provider reports unhealthy; new routes avoid it"
                    : "none observed"));
    List<ProviderInfoRow> configuration =
        List.of(
            new ProviderInfoRow(
                "Default for",
                routes.configuredRoutes().isEmpty()
                    ? "none"
                    : String.join(
                        ", ",
                        routes.configuredRoutes().stream().map(ProviderRouteView::name).toList())),
            new ProviderInfoRow("Retry", "external ngrok agent managed outside the app"),
            new ProviderInfoRow("Quota source", meter.sourceLabel()));
    return new ProviderDetailView(
        provider,
        "ngrok",
        state,
        "control plane" + SEPARATOR + "resolve + redirect only",
        degradedNotice("ngrok", state),
        meter.requestPermille(),
        true,
        overview,
        quotaUsage,
        routes.serving(),
        history(provider),
        healthSelection,
        routes.configuredRoutes(),
        configuration,
        routes.lastHostname(),
        routes.relatedServices());
  }

  private NgrokQuotaViewModel ngrokView() {
    NgrokQuotaViewModel view = new NgrokQuotaViewModel();
    view.replace(ngrokQuota);
    return view;
  }

  private ProviderRoutes collectRoutes(String provider) {
    List<ProviderRouteView> serving = new ArrayList<>();
    List<ProviderRouteView> configured = new ArrayList<>();
    List<String> related = new ArrayList<>();
    String lastHostname = "";
    long latestHostIssuedAt = Long.MIN_VALUE;
    for (ServiceListEntry entry : services.entries()) {
      Optional<Route> route = entry.route();
      Optional<Endpoint> endpoint = entry.endpoint();
      boolean configuredMatch =
          route
              .map(value -> matchesProvider(value.tunnelProvider().wireValue(), provider))
              .orElse(false);
      boolean endpointMatch =
          endpoint
              .map(value -> matchesProvider(value.provider().wireValue(), provider))
              .orElse(false);
      if (!configuredMatch && !endpointMatch) {
        continue;
      }
      related.add(entry.name());
      ShortcutMode mode = route.map(Route::shortcutMode).orElse(entry.shortcutMode());
      if (configuredMatch && route.isPresent()) {
        Route value = route.get();
        configured.add(
            new ProviderRouteView(
                entry.name(),
                value.publicPath()
                    + " \u2192 "
                    + value.upstream()
                    + SEPARATOR
                    + value.protocol().wireValue()
                    + SEPARATOR
                    + "tunnel "
                    + value.tunnelProvider().wireValue()
                    + SEPARATOR
                    + "owner "
                    + ownerLabel(value.tunnelOwner())));
      }
      if (endpointMatch && endpoint.isPresent()) {
        Endpoint current = endpoint.get();
        String endpointText =
            mode == ShortcutMode.LOCAL_ONLY
                ? "local-only (no public endpoint)"
                : current.endpoint();
        serving.add(
            new ProviderRouteView(
                entry.name(),
                endpointText
                    + SEPARATOR
                    + "gen "
                    + current.generation()
                    + SEPARATOR
                    + healthText(current)
                    + SEPARATOR
                    + expiryText(current)));
        if (mode != ShortcutMode.LOCAL_ONLY && current.issuedAt() >= latestHostIssuedAt) {
          String host = hostOf(current.endpoint());
          if (!host.isEmpty()) {
            lastHostname = host;
            latestHostIssuedAt = current.issuedAt();
          }
        }
      }
    }
    return new ProviderRoutes(
        List.copyOf(serving), List.copyOf(configured), lastHostname, List.copyOf(related));
  }

  private List<ProviderHealthEvent> history(String provider) {
    return healthHistory.getOrDefault(canonicalProvider(provider), List.of());
  }

  private Optional<ProviderQuotaEntry> findNgrokEntry() {
    for (ProviderQuotaEntry entry : quota.entries()) {
      if (isNgrokProvider(entry.provider())) {
        return Optional.of(entry);
      }
    }
    return Optional.empty();
  }

  private Optional<ProviderQuotaEntry> findEntry(String provider) {
    for (ProviderQuotaEntry entry : quota.entries()) {
      if (entry.provider().equals(provider)) {
        return Optional.of(entry);
      }
    }
    return Optional.empty();
  }

  private ProviderPoolState controlState(ProviderQuotaEntry entry) {
    if (entry != null && entry.health() == EndpointHealth.UNHEALTHY) {
      return ProviderPoolState.DEGRADED;
    }
    return running ? ProviderPoolState.ACTIVE : ProviderPoolState.STANDBY;
  }

  private static ProviderPoolState poolState(ProviderQuotaEntry entry) {
    if (entry.capabilities().isEmpty()) {
      return ProviderPoolState.NOT_CONFIGURED;
    }
    if (entry.health() == EndpointHealth.UNHEALTHY) {
      return ProviderPoolState.DEGRADED;
    }
    return entry.activeServices() > 0 ? ProviderPoolState.ACTIVE : ProviderPoolState.STANDBY;
  }

  private static String autoSelection(ProviderPoolState state) {
    return switch (state) {
      case DEGRADED -> "paused until health recovers";
      case NOT_CONFIGURED -> "unavailable (not registered)";
      case ACTIVE, STANDBY -> "eligible";
    };
  }

  private static String degradedNotice(String title, ProviderPoolState state) {
    if (state != ProviderPoolState.DEGRADED) {
      return "";
    }
    return title
        + " is degraded: provider health is unhealthy. New routes avoid this provider until health"
        + " recovers.";
  }

  private static String summary(ProviderQuotaEntry entry) {
    Optional<TunnelCapabilities> capabilities = entry.capabilities();
    if (capabilities.isEmpty()) {
      return "unregistered provider";
    }
    return lifetimeLabel(capabilities)
        + SEPARATOR
        + protocolsLabel(capabilities)
        + SEPARATOR
        + accountLabel(capabilities);
  }

  private static String usage(int activeServices) {
    return "Active endpoints " + activeServices + SEPARATOR + "quota: unknown";
  }

  private static String protocolsLabel(Optional<TunnelCapabilities> capabilities) {
    if (capabilities.isEmpty()) {
      return "unknown";
    }
    List<String> names = new ArrayList<>();
    for (TunnelProtocol protocol : capabilities.get().protocols()) {
      names.add(protocol.name());
    }
    return String.join(" + ", names);
  }

  private static String lifetimeLabel(Optional<TunnelCapabilities> capabilities) {
    if (capabilities.isEmpty()) {
      return "unknown";
    }
    return capabilities
        .get()
        .lifetime()
        .map(duration -> "~" + formatDuration(duration))
        .orElse("session-based");
  }

  private static String formatDuration(Duration duration) {
    long seconds = duration.getSeconds();
    if (seconds % 60L == 0) {
      return (seconds / 60L) + " min";
    }
    return seconds + " s";
  }

  private static String accountLabel(Optional<TunnelCapabilities> capabilities) {
    if (capabilities.isEmpty()) {
      return "unknown";
    }
    TunnelCapabilities value = capabilities.get();
    if (value.authModes().contains(TunnelAuth.NONE)) {
      return "None";
    }
    if (value.authModes().contains(TunnelAuth.ACCOUNT_TOKEN)) {
      return "Account required";
    }
    if (value.authModes().contains(TunnelAuth.SSH_KEY)) {
      return "SSH key";
    }
    return value.authModes().stream()
        .map(mode -> mode.name().toLowerCase(Locale.ROOT))
        .toList()
        .toString();
  }

  private static String displayTitle(String provider) {
    return switch (provider) {
      case "cloudflare-quick" -> "Cloudflare Quick";
      case "pinggy" -> "Pinggy";
      case "localhost-run" -> "localhost.run";
      case "serveo" -> "Serveo";
      case "tailscale-serve" -> "Tailscale Serve";
      case "tailscale-funnel" -> "Tailscale Funnel";
      case "zrok" -> "zrok";
      case "ngrok", "ngrok-direct" -> "ngrok";
      case "bore" -> "bore";
      default -> provider;
    };
  }

  private String healthText(Endpoint endpoint) {
    return endpoint.isExpiredAt(lastNow) ? "expired" : endpoint.health().wireValue();
  }

  private String expiryText(Endpoint endpoint) {
    if (endpoint.isExpiredAt(lastNow)) {
      return "expired";
    }
    return "expires in "
        + Countdown.remaining(endpoint.expiresAt(), lastNow)
        + SEPARATOR
        + "rotate in "
        + Countdown.remaining(endpoint.leaseExpiresAt(), lastNow);
  }

  private static String ownerLabel(TunnelOwner owner) {
    return switch (owner) {
      case SERVICE -> "gadget-managed";
      case SUPERVISED -> "supervised";
      case PHONE -> "phone-managed";
    };
  }

  private static String hostOf(String address) {
    try {
      URI uri = URI.create(address.contains("://") ? address : "tcp://" + address);
      String host = uri.getHost();
      return host == null ? "" : host;
    } catch (IllegalArgumentException error) {
      return "";
    }
  }

  private static boolean matchesProvider(String candidate, String provider) {
    if (provider.equals(candidate)) {
      return true;
    }
    return NGROK.equals(provider) && "ngrok-direct".equals(candidate);
  }

  private static boolean isNgrokProvider(String provider) {
    return NGROK.equals(provider) || "ngrok-direct".equals(provider);
  }

  private static String canonicalProvider(String provider) {
    return isNgrokProvider(provider) ? NGROK : provider;
  }

  private static String requireName(String name) {
    String value = Objects.requireNonNull(name, "name").strip();
    if (value.isEmpty()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    return value;
  }

  private record ProviderRoutes(
      List<ProviderRouteView> serving,
      List<ProviderRouteView> configuredRoutes,
      String lastHostname,
      List<String> relatedServices) {}
}
