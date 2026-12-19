package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.state.AppChange;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Android-free Status screen model: directory health, domain, listening state and route issues. */
public final class StatusViewModel {
  private static final String SEPARATOR = " \u00b7 ";
  private static final String NOT_CONFIGURED = "not configured";
  private static final String NO_ROUTES_CTA = "No routes yet \u2192 Add route";
  private static final String ATTENTION_CTA = "Needs attention \u2192";

  private String domain = "";
  private String listenAddress = "";

  public void setDirectory(String domain, String listenAddress) {
    Objects.requireNonNull(domain, "domain");
    if (listenAddress == null || listenAddress.isBlank()) {
      throw new IllegalArgumentException("listenAddress must not be blank");
    }
    this.domain = domain.strip();
    this.listenAddress = listenAddress.strip();
  }

  public StatusView view(AppStateSnapshot snapshot, long now) {
    return view(snapshot, now, ZoneId.systemDefault());
  }

  public StatusView view(AppStateSnapshot snapshot, long now, ZoneId zone) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(zone, "zone");
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
    boolean running = snapshot.running();
    boolean domainConfigured = !domain.isEmpty();
    RouteHealth routeHealth = routeHealth(snapshot, now, zone);
    String headline = running ? "Directory running" : "Directory stopped";
    String domainLine = "Domain: " + (domainConfigured ? domain : NOT_CONFIGURED);
    String health = running ? "/_health ok" : "/_health unavailable";
    String listenLine = "Listening: " + listenAddress + SEPARATOR + health;
    String routesLine = "Routes healthy: " + routeHealth.healthy() + " / " + routeHealth.total();
    RouteHealthTone tone = routeTone(routeHealth);
    String routesCta = routesCta(routeHealth);
    List<StatusAttentionItem> attentionItems =
        attentionItems(running, snapshot, routeHealth, domainConfigured);
    String attentionText = joinAttention(attentionItems);
    return new StatusView(
        running,
        snapshot.killSwitchEngaged(),
        domainConfigured,
        headline,
        domainLine,
        listenLine,
        routesLine,
        routesCta,
        tone,
        attentionText,
        attentionItems);
  }

  public String syncedLabel(AppStateSnapshot snapshot, long now, ZoneId zone) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(zone, "zone");
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
    if (snapshot.recentChanges().isEmpty()) {
      return "synced \u00b7 no changes yet";
    }
    AppChange latest = snapshot.recentChanges().get(0);
    return "synced \u00b7 "
        + latest.actor().wireValue()
        + " "
        + HumanTime.clock(latest.occurredAt(), now, zone);
  }

  private static RouteHealthTone routeTone(RouteHealth routeHealth) {
    if (routeHealth.total() == 0) {
      return RouteHealthTone.EMPTY;
    }
    if (routeHealth.healthy() == routeHealth.total()) {
      return RouteHealthTone.HEALTHY;
    }
    return routeHealth.healthy() == 0 ? RouteHealthTone.CRITICAL : RouteHealthTone.WARNING;
  }

  private static String routesCta(RouteHealth routeHealth) {
    if (routeHealth.total() == 0) {
      return NO_ROUTES_CTA;
    }
    return routeHealth.healthy() == routeHealth.total() ? "" : ATTENTION_CTA;
  }

  private static RouteHealth routeHealth(AppStateSnapshot snapshot, long now, ZoneId zone) {
    int total = 0;
    int healthy = 0;
    List<StatusAttentionItem> issues = new ArrayList<>();
    for (ServiceListEntry entry : snapshot.services().entries()) {
      total++;
      Optional<Endpoint> endpoint = entry.endpoint();
      if (endpoint.isEmpty()) {
        issues.add(missingEndpointIssue(snapshot, entry.name(), now, zone));
        continue;
      }
      Endpoint current = endpoint.get();
      if (current.isExpiredAt(now)) {
        String since = "since " + HumanTime.localWithRelative(expiredSince(current), now, zone);
        String cause =
            likelyCause(
                snapshot, current.gadget(), now, zone, "agent connected; rotation has not run yet");
        issues.add(
            new StatusAttentionItem(
                Optional.of(entry.name()),
                Optional.empty(),
                entry.name() + " (expired)",
                attentionDetail(since, cause)));
      } else if (current.health() != EndpointHealth.HEALTHY) {
        String problem = current.health().wireValue();
        String since = "since " + HumanTime.localWithRelative(current.issuedAt(), now, zone);
        String cause =
            likelyCause(
                snapshot,
                current.gadget(),
                now,
                zone,
                "agent connected; endpoint health check failing");
        issues.add(
            new StatusAttentionItem(
                Optional.of(entry.name()),
                Optional.empty(),
                entry.name() + " (" + problem + ")",
                attentionDetail(since, cause)));
      } else {
        healthy++;
      }
    }
    return new RouteHealth(total, healthy, issues);
  }

  private static StatusAttentionItem missingEndpointIssue(
      AppStateSnapshot snapshot, String routeName, long now, ZoneId zone) {
    Optional<GadgetPresence> offline = firstDisconnected(snapshot);
    String since = "";
    String cause;
    if (offline.isPresent()) {
      GadgetPresence gadget = offline.get();
      cause = "agent disconnected (" + gadget.gadget() + ")";
      if (gadget.lastSeenAt().isPresent()) {
        since = "since " + HumanTime.localWithRelative(gadget.lastSeenAt().getAsLong(), now, zone);
      }
    } else {
      cause = "agent not connected or route not registered";
    }
    return new StatusAttentionItem(
        Optional.of(routeName),
        Optional.empty(),
        routeName + " (no endpoint)",
        attentionDetail(since, cause));
  }

  private static String likelyCause(
      AppStateSnapshot snapshot, String gadgetName, long now, ZoneId zone, String connectedCause) {
    Optional<GadgetPresence> presence = findPresence(snapshot, gadgetName);
    if (presence.isPresent()) {
      GadgetPresence gadget = presence.get();
      if (!gadget.connected()) {
        return disconnectedCause(gadget, now, zone);
      }
      return connectedCause;
    }
    Optional<GadgetPresence> offline = firstDisconnected(snapshot);
    if (offline.isPresent()) {
      return disconnectedCause(offline.get(), now, zone);
    }
    return "agent not connected or no live session";
  }

  private static String disconnectedCause(GadgetPresence gadget, long now, ZoneId zone) {
    if (gadget.lastSeenAt().isPresent()) {
      return "agent disconnected ("
          + gadget.gadget()
          + " last seen "
          + HumanTime.localWithRelative(gadget.lastSeenAt().getAsLong(), now, zone)
          + ")";
    }
    return "agent disconnected (" + gadget.gadget() + ")";
  }

  private static Optional<GadgetPresence> findPresence(AppStateSnapshot snapshot, String gadget) {
    for (GadgetPresence presence : snapshot.gadgetPresence()) {
      if (presence.gadget().equals(gadget)) {
        return Optional.of(presence);
      }
    }
    return Optional.empty();
  }

  private static Optional<GadgetPresence> firstDisconnected(AppStateSnapshot snapshot) {
    for (GadgetPresence presence : snapshot.gadgetPresence()) {
      if (!presence.connected()) {
        return Optional.of(presence);
      }
    }
    return Optional.empty();
  }

  private static long expiredSince(Endpoint endpoint) {
    return Math.min(endpoint.expiresAt(), endpoint.leaseExpiresAt());
  }

  private static String attentionDetail(String since, String cause) {
    StringBuilder detail = new StringBuilder();
    if (!since.isBlank()) {
      detail.append(since);
    }
    if (!cause.isBlank()) {
      if (detail.length() > 0) {
        detail.append(SEPARATOR);
      }
      detail.append("likely cause: ").append(cause);
    }
    return detail.toString();
  }

  private static List<StatusAttentionItem> attentionItems(
      boolean running,
      AppStateSnapshot snapshot,
      RouteHealth routeHealth,
      boolean domainConfigured) {
    if (snapshot.killSwitchEngaged()) {
      return List.of(
          new StatusAttentionItem(
              Optional.empty(),
              Optional.empty(),
              StatusAttentionTarget.SETTINGS_DANGER,
              "Kill switch is engaged",
              "Re-enable the directory to serve routes."));
    }
    if (!running) {
      return List.of(
          new StatusAttentionItem(
              Optional.empty(),
              Optional.empty(),
              StatusAttentionTarget.SETTINGS_LIFECYCLE,
              "Directory is stopped",
              "Start it from Settings to serve routes."));
    }
    List<StatusAttentionItem> items = new ArrayList<>(routeHealth.issues());
    for (ProviderQuotaEntry entry : snapshot.quota().entries()) {
      if (entry.health() == EndpointHealth.UNHEALTHY) {
        items.add(
            new StatusAttentionItem(
                Optional.empty(),
                Optional.of(entry.provider()),
                StatusAttentionTarget.PROVIDER,
                entry.provider() + " (provider unhealthy)",
                "likely cause: provider reports unhealthy; new routes avoid it"));
      }
    }
    if (!domainConfigured) {
      items.add(
          new StatusAttentionItem(
              Optional.empty(),
              Optional.empty(),
              StatusAttentionTarget.SETTINGS_DOMAIN,
              "Domain not configured",
              "Set the ngrok domain in Settings to resolve public routes."));
    }
    if (routeHealth.total() == 0) {
      items.add(
          new StatusAttentionItem(
              Optional.empty(),
              Optional.empty(),
              StatusAttentionTarget.CREATE_ROUTE,
              "No routes yet",
              "Add a route to serve a local service."));
    }
    if (snapshot.ngrokQuota().source() == NgrokQuotaMeter.Source.LOCAL_NO_TOKEN) {
      items.add(
          new StatusAttentionItem(
              Optional.empty(),
              Optional.empty(),
              StatusAttentionTarget.SETTINGS_NGROK,
              "Ngrok token not configured",
              "Connect OAuth or save a scoped PAT in Settings for account quota."));
    }
    return List.copyOf(items);
  }

  private static String joinAttention(List<StatusAttentionItem> items) {
    StringBuilder text = new StringBuilder();
    for (StatusAttentionItem item : items) {
      if (text.length() > 0) {
        text.append("\n");
      }
      text.append(item.text());
    }
    return text.toString();
  }

  private record RouteHealth(int total, int healthy, List<StatusAttentionItem> issues) {}
}
