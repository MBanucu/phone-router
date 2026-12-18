package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashSet;
import java.util.List;

/** Client subscribe message on /_events: the services the subscriber wants to watch. */
public record SubscribeMessage(List<String> services) {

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
  }

  public static SubscribeMessage fromJson(String json) {
    return new SubscribeMessage(JsonObject.parse(json).requireStringList("services"));
  }
}
