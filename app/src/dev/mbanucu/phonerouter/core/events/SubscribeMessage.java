package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Client subscribe message on /_events: watched services, optional per-service `since` and optional
 * transport preference fallback list.
 */
public record SubscribeMessage(
    List<String> services, Map<String, Long> since, EventTransportStrategy transports) {

  public SubscribeMessage(List<String> services, Map<String, Long> since) {
    this(services, since, EventTransportStrategy.defaults());
  }

  public SubscribeMessage {
    if (services == null) {
      throw new IllegalArgumentException("services must not be null");
    }
    if (services.isEmpty()) {
      throw new IllegalArgumentException("services must not be empty");
    }
    LinkedHashSet<String> unique = new LinkedHashSet<>();
    for (String service : services) {
      if (service == null || service.isBlank()) {
        throw new IllegalArgumentException("service must not be blank");
      }
      unique.add(service);
    }
    services = List.copyOf(unique);
    if (since == null) {
      throw new IllegalArgumentException("since must not be null");
    }
    Map<String, Long> validated = new LinkedHashMap<>();
    for (Map.Entry<String, Long> entry : since.entrySet()) {
      String service = entry.getKey();
      Long generation = entry.getValue();
      if (service == null || service.isBlank()) {
        throw new IllegalArgumentException("since service must not be blank");
      }
      if (generation == null) {
        throw new IllegalArgumentException("since generation must not be null");
      }
      if (generation < 0) {
        throw new IllegalArgumentException("since generation must not be negative: " + generation);
      }
      validated.put(service, generation);
    }
    since = Map.copyOf(validated);
    if (transports == null) {
      throw new IllegalArgumentException("transports must not be null");
    }
  }

  public static SubscribeMessage fromJson(String json) {
    JsonObject object = JsonObject.parse(json);
    EventTransportStrategy transports =
        object.has("transports")
            ? EventTransportStrategy.fromWireValues(object.requireStringList("transports"))
            : EventTransportStrategy.defaults();
    return new SubscribeMessage(
        object.requireStringList("services"),
        parseSince(object.optionalObject("since")),
        transports);
  }

  private static Map<String, Long> parseSince(Map<String, Object> fields) {
    Map<String, Long> since = new LinkedHashMap<>();
    for (Map.Entry<String, Object> entry : fields.entrySet()) {
      if (!(entry.getValue() instanceof Long)) {
        throw new IllegalArgumentException("since." + entry.getKey() + " must be an integer");
      }
      since.put(entry.getKey(), (Long) entry.getValue());
    }
    return since;
  }
}
