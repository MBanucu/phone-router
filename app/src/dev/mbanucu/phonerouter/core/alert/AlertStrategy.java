package dev.mbanucu.phonerouter.core.alert;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Alert routing and quieting policy: per-severity ordered channel chains, same-event dedupe window
 * and per-service rate limit window.
 */
public record AlertStrategy(
    Map<AlertSeverity, List<AlertChannelKind>> routes,
    long dedupeWindowMillis,
    long rateWindowMillis,
    int maxPerWindow) {

  public AlertStrategy {
    if (routes == null) {
      throw new IllegalArgumentException("routes must not be null");
    }
    Map<AlertSeverity, List<AlertChannelKind>> ordered = new EnumMap<>(AlertSeverity.class);
    for (AlertSeverity severity : AlertSeverity.values()) {
      List<AlertChannelKind> chain = routes.get(severity);
      if (chain == null || chain.isEmpty()) {
        throw new IllegalArgumentException(
            "missing alert route for severity: " + severity.wireValue());
      }
      List<AlertChannelKind> copy = new ArrayList<>();
      for (AlertChannelKind kind : chain) {
        if (kind == null) {
          throw new IllegalArgumentException("alert channel kind must not be null");
        }
        if (copy.contains(kind)) {
          throw new IllegalArgumentException("duplicate alert channel: " + kind.wireValue());
        }
        copy.add(kind);
      }
      ordered.put(severity, List.copyOf(copy));
    }
    if (dedupeWindowMillis < 0) {
      throw new IllegalArgumentException(
          "dedupeWindowMillis must not be negative: " + dedupeWindowMillis);
    }
    if (rateWindowMillis <= 0) {
      throw new IllegalArgumentException("rateWindowMillis must be positive: " + rateWindowMillis);
    }
    if (maxPerWindow <= 0) {
      throw new IllegalArgumentException("maxPerWindow must be positive: " + maxPerWindow);
    }
    routes = Map.copyOf(ordered);
  }

  public static AlertStrategy defaults() {
    List<AlertChannelKind> chain =
        List.of(
            AlertChannelKind.ANDROID_NOTIFICATION,
            AlertChannelKind.WEBHOOK,
            AlertChannelKind.LOG_ONLY);
    Map<AlertSeverity, List<AlertChannelKind>> routes = new EnumMap<>(AlertSeverity.class);
    for (AlertSeverity severity : AlertSeverity.values()) {
      routes.put(severity, chain);
    }
    return new AlertStrategy(routes, 60_000L, 60_000L, 10);
  }

  public List<AlertChannelKind> route(AlertSeverity severity) {
    if (severity == null) {
      throw new IllegalArgumentException("severity must not be null");
    }
    return routes.get(severity);
  }

  public Map<String, Object> toFields() {
    Map<String, Object> routeFields = new LinkedHashMap<>();
    for (AlertSeverity severity : AlertSeverity.values()) {
      routeFields.put(
          severity.wireValue(),
          routes.get(severity).stream().map(AlertChannelKind::wireValue).toList());
    }
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("routes", routeFields);
    fields.put("dedupeWindowMillis", dedupeWindowMillis);
    fields.put("rateWindowMillis", rateWindowMillis);
    fields.put("maxPerWindow", maxPerWindow);
    return fields;
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public static AlertStrategy fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static AlertStrategy fromObject(JsonObject object) {
    if (object == null) {
      throw new IllegalArgumentException("object must not be null");
    }
    Map<String, Object> rawRoutes = object.optionalObject("routes");
    Map<AlertSeverity, List<AlertChannelKind>> routes = new EnumMap<>(AlertSeverity.class);
    for (Map.Entry<String, Object> entry : rawRoutes.entrySet()) {
      AlertSeverity severity = AlertSeverity.fromWire(entry.getKey());
      routes.put(severity, parseKinds(severity, entry.getValue()));
    }
    long maxPerWindow = object.requireLong("maxPerWindow");
    if (maxPerWindow > Integer.MAX_VALUE) {
      throw new IllegalArgumentException("maxPerWindow is too large: " + maxPerWindow);
    }
    return new AlertStrategy(
        routes,
        object.requireLong("dedupeWindowMillis"),
        object.requireLong("rateWindowMillis"),
        (int) maxPerWindow);
  }

  private static List<AlertChannelKind> parseKinds(AlertSeverity severity, Object value) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException("route for " + severity.wireValue() + " must be an array");
    }
    List<AlertChannelKind> kinds = new ArrayList<>();
    for (Object item : (List<?>) value) {
      if (!(item instanceof String)) {
        throw new IllegalArgumentException(
            "route for " + severity.wireValue() + " must contain channel names");
      }
      kinds.add(AlertChannelKind.fromWire((String) item));
    }
    return kinds;
  }
}
