package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Android-free Status screen model: directory health, domain, listening state and route issues. */
public final class StatusViewModel {
  private static final String SEPARATOR = " \u00b7 ";
  private static final String NOT_CONFIGURED = "not configured";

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
    Objects.requireNonNull(snapshot, "snapshot");
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
    boolean running = snapshot.running();
    RouteHealth routeHealth = routeHealth(snapshot, now);
    String headline = running ? "Directory running" : "Directory stopped";
    String domainLine = "Domain: " + (domain.isEmpty() ? NOT_CONFIGURED : domain);
    String health = running ? "/_health ok" : "/_health unavailable";
    String listenLine = "Listening: " + listenAddress + SEPARATOR + health;
    String routesLine = "Routes healthy: " + routeHealth.healthy() + " / " + routeHealth.total();
    String attentionText =
        attentionText(running, snapshot.killSwitchEngaged(), routeHealth.issues());
    return new StatusView(
        running,
        snapshot.killSwitchEngaged(),
        headline,
        domainLine,
        listenLine,
        routesLine,
        attentionText);
  }

  private static RouteHealth routeHealth(AppStateSnapshot snapshot, long now) {
    int total = 0;
    int healthy = 0;
    List<String> issues = new ArrayList<>();
    for (ServiceListEntry entry : snapshot.services().entries()) {
      total++;
      Optional<Endpoint> endpoint = entry.endpoint();
      if (endpoint.isEmpty()) {
        issues.add(entry.name() + " (no endpoint)");
        continue;
      }
      Endpoint current = endpoint.get();
      if (current.leaseExpiresAt() <= now || current.expiresAt() <= now) {
        issues.add(entry.name() + " (expired)");
      } else if (current.health() != EndpointHealth.HEALTHY) {
        issues.add(entry.name() + " (" + current.health().wireValue() + ")");
      } else {
        healthy++;
      }
    }
    return new RouteHealth(total, healthy, issues);
  }

  private static String attentionText(
      boolean running, boolean killSwitchEngaged, List<String> issues) {
    if (killSwitchEngaged) {
      return "Kill switch is engaged. Re-enable the directory to serve routes.";
    }
    if (!running) {
      return "Directory is stopped. Start it from Settings to serve routes.";
    }
    if (issues.isEmpty()) {
      return "";
    }
    return "Unhealthy routes: " + String.join(", ", issues);
  }

  private record RouteHealth(int total, int healthy, List<String> issues) {}
}
