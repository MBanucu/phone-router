package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;

/** Config for one phone-managed service: its name, phone-local port and tunnel strategy. */
public record ManagedService(String service, int localPort, ProviderStrategy strategy) {

  public ManagedService {
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    if (service.contains("/")) {
      throw new IllegalArgumentException("service must not contain '/': " + service);
    }
    if (localPort < 1 || localPort > 65535) {
      throw new IllegalArgumentException("localPort must be between 1 and 65535: " + localPort);
    }
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("service", service);
    fields.put("localPort", localPort);
    fields.put("strategy", strategy.toFields());
    return Json.stringify(fields);
  }

  public static ManagedService fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static ManagedService fromObject(JsonObject object) {
    String service = object.requireString("service");
    long port = object.requireLong("localPort");
    if (port < 1 || port > 65535) {
      throw new IllegalArgumentException("localPort must be between 1 and 65535: " + port);
    }
    ProviderStrategy strategy =
        ProviderStrategy.fromObject(JsonObject.of(object.optionalObject("strategy")));
    return new ManagedService(service, (int) port, strategy);
  }
}
