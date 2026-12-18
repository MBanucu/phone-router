package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Android-free Gadgets screen model: clickable list tiles and a detail page with connection/token
 * state, owned routes and current endpoint rendered from shared app state.
 */
public final class GadgetsViewModel {
  private static final String EMPTY_TEXT = "No gadgets yet";
  private static final String SEPARATOR = " \u00b7 ";
  private static final String NO_ENDPOINT = "no endpoint";
  private static final String NO_PUBLIC_ENDPOINT = "local-only (no public endpoint)";
  private static final DateTimeFormatter CLOCK_TIME = DateTimeFormatter.ofPattern("HH:mm");
  private static final DateTimeFormatter DATE_TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

  private List<GadgetSummary> gadgets = List.of();
  private ServiceListSnapshot services = ServiceListSnapshot.empty();
  private Map<String, GadgetPresence> presenceByGadget = Map.of();

  /** Replaces state from the shared snapshot; list/detail refresh live on every update. */
  public void replace(
      List<GadgetSummary> updatedGadgets,
      ServiceListSnapshot updatedServices,
      List<GadgetPresence> updatedPresence) {
    List<GadgetSummary> requiredGadgets =
        List.copyOf(Objects.requireNonNull(updatedGadgets, "gadgets"));
    ServiceListSnapshot requiredServices = Objects.requireNonNull(updatedServices, "services");
    List<GadgetPresence> requiredPresence =
        List.copyOf(Objects.requireNonNull(updatedPresence, "presence"));
    Map<String, GadgetPresence> byGadget = new HashMap<>();
    for (GadgetPresence presence : requiredPresence) {
      byGadget.put(presence.gadget(), presence);
    }
    gadgets = requiredGadgets;
    services = requiredServices;
    presenceByGadget = Map.copyOf(byGadget);
  }

  public GadgetListView list(long now) {
    requireClock(now);
    List<GadgetListTile> tiles = new ArrayList<>();
    for (GadgetSummary gadget : gadgets) {
      GadgetConnectionState state = state(gadget);
      String summary =
          gadget.provider().wireValue()
              + SEPARATOR
              + tokenText(gadget)
              + SEPARATOR
              + "last seen "
              + lastSeenText(gadget.name(), state, now);
      tiles.add(new GadgetListTile(gadget.name(), state, summary));
    }
    int count = tiles.size();
    return new GadgetListView(
        tiles.isEmpty(), count + (count == 1 ? " gadget" : " gadgets"), EMPTY_TEXT, tiles);
  }

  public Optional<GadgetDetailView> detail(String name, long now) {
    return detail(name, now, ZoneId.systemDefault());
  }

  public Optional<GadgetDetailView> detail(String name, long now, ZoneId zone) {
    String gadgetName = requireName(name);
    requireClock(now);
    Objects.requireNonNull(zone, "zone");
    Optional<GadgetSummary> found = findGadget(gadgetName);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    GadgetSummary gadget = found.get();
    GadgetConnectionState state = state(gadget);
    List<GadgetRouteView> routes = routes(gadget.name(), now);
    Endpoint primary = primaryEndpoint(gadget.name());
    String lastSeen = lastSeenText(gadget.name(), state, now);
    return Optional.of(
        new GadgetDetailView(
            gadget.name(),
            state,
            gadget.provider().wireValue() + SEPARATOR + "last seen " + lastSeen,
            sessionText(gadget.name(), state, now),
            snapshotText(routes, primary, state),
            gadget.tokenId().orElse("none"),
            createdText(gadget, now, zone),
            gadget.provider().wireValue(),
            routes,
            primaryEndpointText(primary),
            primary == null ? "none" : Long.toString(primary.generation()),
            primary == null ? "none" : expiryText(primary, now),
            primary == null ? NO_ENDPOINT : healthText(primary, now)));
  }

  /** Service names whose current endpoint is owned by the gadget, for audit filtering. */
  public List<String> ownedServices(String name) {
    String gadgetName = requireName(name);
    List<String> owned = new ArrayList<>();
    for (ServiceListEntry entry : services.entries()) {
      Optional<Endpoint> endpoint = entry.endpoint();
      if (endpoint.isPresent() && endpoint.get().gadget().equals(gadgetName)) {
        owned.add(entry.name());
      }
    }
    return List.copyOf(owned);
  }

  private Optional<GadgetSummary> findGadget(String name) {
    for (GadgetSummary gadget : gadgets) {
      if (gadget.name().equals(name)) {
        return Optional.of(gadget);
      }
    }
    return Optional.empty();
  }

  private GadgetConnectionState state(GadgetSummary gadget) {
    if (!gadget.tokenActive()) {
      return GadgetConnectionState.REVOKED;
    }
    GadgetPresence presence = presenceByGadget.get(gadget.name());
    return presence != null && presence.connected()
        ? GadgetConnectionState.CONNECTED
        : GadgetConnectionState.OFFLINE;
  }

  private String tokenText(GadgetSummary gadget) {
    if (!gadget.tokenActive()) {
      return "token revoked";
    }
    return "token " + gadget.tokenId().orElse("unknown");
  }

  private String lastSeenText(String gadgetName, GadgetConnectionState state, long now) {
    if (state == GadgetConnectionState.CONNECTED) {
      return "now";
    }
    GadgetPresence presence = presenceByGadget.get(gadgetName);
    if (presence == null || presence.lastSeenAt().isEmpty()) {
      return "unknown";
    }
    return relativeAge(presence.lastSeenAt().getAsLong(), now);
  }

  private String sessionText(String gadgetName, GadgetConnectionState state, long now) {
    if (state == GadgetConnectionState.REVOKED) {
      return "WSS offline" + SEPARATOR + "token revoked";
    }
    GadgetPresence presence = presenceByGadget.get(gadgetName);
    if (state == GadgetConnectionState.CONNECTED) {
      if (presence == null || presence.lastSeenAt().isEmpty()) {
        return "WSS connected";
      }
      return "WSS connected"
          + SEPARATOR
          + "heartbeat "
          + relativeAge(presence.lastSeenAt().getAsLong(), now);
    }
    if (presence == null || presence.lastSeenAt().isEmpty()) {
      return "WSS offline" + SEPARATOR + "no session recorded";
    }
    return "WSS offline"
        + SEPARATOR
        + "last seen "
        + relativeAge(presence.lastSeenAt().getAsLong(), now);
  }

  private String snapshotText(
      List<GadgetRouteView> routes, Endpoint primary, GadgetConnectionState state) {
    if (routes.isEmpty() || primary == null) {
      return "no registered routes";
    }
    String sync =
        switch (state) {
          case CONNECTED -> "in sync";
          case OFFLINE -> "awaiting agent";
          case REVOKED -> "token revoked";
        };
    return "gen " + primary.generation() + SEPARATOR + sync;
  }

  private String createdText(GadgetSummary gadget, long now, ZoneId zone) {
    if (gadget.createdAt().isEmpty()) {
      return "not recorded";
    }
    long createdAt = gadget.createdAt().get();
    Instant instant = Instant.ofEpochMilli(createdAt);
    LocalDate createdDate = instant.atZone(zone).toLocalDate();
    LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
    String time =
        createdDate.equals(today)
            ? "today " + CLOCK_TIME.format(instant.atZone(zone))
            : DATE_TIME.format(instant.atZone(zone));
    if (gadget.createdBy().isBlank()) {
      return time;
    }
    return time + SEPARATOR + "via " + gadget.createdBy();
  }

  private List<GadgetRouteView> routes(String gadgetName, long now) {
    List<GadgetRouteView> views = new ArrayList<>();
    for (ServiceListEntry entry : services.entries()) {
      Optional<Endpoint> endpoint = entry.endpoint();
      if (endpoint.isEmpty() || !endpoint.get().gadget().equals(gadgetName)) {
        continue;
      }
      Endpoint current = endpoint.get();
      Route route = entry.route().orElse(null);
      ShortcutMode mode = route == null ? entry.shortcutMode() : route.shortcutMode();
      String target =
          route == null ? "no route config" : route.publicPath() + " \u2192 " + route.upstream();
      String endpointText =
          mode == ShortcutMode.LOCAL_ONLY ? NO_PUBLIC_ENDPOINT : current.endpoint();
      String health = healthText(current, now);
      String summary =
          endpointText
              + SEPARATOR
              + "gen "
              + current.generation()
              + SEPARATOR
              + health
              + SEPARATOR
              + expiryText(current, now);
      views.add(new GadgetRouteView(entry.name(), target, summary));
    }
    return List.copyOf(views);
  }

  private Endpoint primaryEndpoint(String gadgetName) {
    Endpoint primary = null;
    for (ServiceListEntry entry : services.entries()) {
      Optional<Endpoint> endpoint = entry.endpoint();
      if (endpoint.isEmpty() || !endpoint.get().gadget().equals(gadgetName)) {
        continue;
      }
      if (primary == null || endpoint.get().generation() > primary.generation()) {
        primary = endpoint.get();
      }
    }
    return primary;
  }

  private String primaryEndpointText(Endpoint primary) {
    if (primary == null) {
      return "none";
    }
    Optional<ServiceListEntry> entry = findService(primary.service());
    ShortcutMode mode =
        entry
            .map(value -> value.route().map(Route::shortcutMode).orElse(value.shortcutMode()))
            .orElse(ShortcutMode.AUTO);
    if (mode == ShortcutMode.LOCAL_ONLY) {
      return NO_PUBLIC_ENDPOINT;
    }
    return primary.endpoint();
  }

  private Optional<ServiceListEntry> findService(String name) {
    for (ServiceListEntry entry : services.entries()) {
      if (entry.name().equals(name)) {
        return Optional.of(entry);
      }
    }
    return Optional.empty();
  }

  private static String expiryText(Endpoint endpoint, long now) {
    if (endpoint.isExpiredAt(now)) {
      return "expired";
    }
    return "in "
        + Countdown.remaining(endpoint.expiresAt(), now)
        + SEPARATOR
        + "rotate in "
        + Countdown.remaining(endpoint.leaseExpiresAt(), now);
  }

  private static String healthText(Endpoint endpoint, long now) {
    return endpoint.isExpiredAt(now) ? "expired" : endpoint.health().wireValue();
  }

  private static String relativeAge(long occurredAt, long now) {
    long elapsed = now - occurredAt;
    if (elapsed < 1_000L) {
      return "now";
    }
    long seconds = elapsed / 1_000L;
    if (seconds < 60L) {
      return seconds + " s ago";
    }
    long minutes = seconds / 60L;
    if (minutes < 60L) {
      return minutes + " min ago";
    }
    long hours = minutes / 60L;
    if (hours < 24L) {
      return hours + " h ago";
    }
    return (hours / 24L) + " d ago";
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
