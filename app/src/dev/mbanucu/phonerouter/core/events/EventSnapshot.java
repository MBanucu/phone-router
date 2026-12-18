package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/** Snapshot of current endpoints sent first to a subscribed events client. */
public record EventSnapshot(List<ServiceSnapshot> services) {
  public static final String TYPE = "snapshot";

  public EventSnapshot {
    Objects.requireNonNull(services, "services");
    for (ServiceSnapshot service : services) {
      Objects.requireNonNull(service, "service");
    }
    services = List.copyOf(services);
  }

  /**
   * Builds the snapshot for the requested services, sorted by name. A requested service without a
   * current endpoint is reported with generation 0 so clients can drop stale cached endpoints.
   */
  public static EventSnapshot current(SqliteEndpointDao endpoints, Collection<String> services) {
    return current(endpoints, services, Set.of());
  }

  /**
   * Builds the snapshot and marks services whose replay cursor fell out of the replay window with
   * `resync: true`, so the client uses this snapshot instead of missed events.
   */
  public static EventSnapshot current(
      SqliteEndpointDao endpoints, Collection<String> services, Set<String> resyncServices) {
    Objects.requireNonNull(endpoints, "endpoints");
    Objects.requireNonNull(resyncServices, "resyncServices");
    List<ServiceSnapshot> entries = new ArrayList<>();
    for (String service : requestedServices(services)) {
      entries.add(
          new ServiceSnapshot(
              service, endpoints.findByService(service), resyncServices.contains(service)));
    }
    return new EventSnapshot(entries);
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", TYPE);
    fields.put("services", services.stream().map(ServiceSnapshot::toFields).toList());
    return Json.stringify(fields);
  }

  private static List<String> requestedServices(Collection<String> services) {
    Objects.requireNonNull(services, "services");
    TreeSet<String> sorted = new TreeSet<>();
    for (String service : services) {
      if (service == null || service.isBlank()) {
        throw new IllegalArgumentException("service must not be blank");
      }
      sorted.add(service);
    }
    if (sorted.isEmpty()) {
      throw new IllegalArgumentException("services must not be empty");
    }
    return List.copyOf(sorted);
  }
}
