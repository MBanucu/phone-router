package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-subscription ordered transport preference: selection walks the list and falls back to the
 * next viable transport. The default chain is WSS, SSE, webhook, pull.
 */
public record EventTransportStrategy(List<EventTransportKind> transports) {

  public EventTransportStrategy {
    if (transports == null) {
      throw new IllegalArgumentException("transports must not be null");
    }
    if (transports.isEmpty()) {
      throw new IllegalArgumentException("transports must not be empty");
    }
    List<EventTransportKind> ordered = new ArrayList<>();
    for (EventTransportKind kind : transports) {
      if (kind == null) {
        throw new IllegalArgumentException("transport kind must not be null");
      }
      if (ordered.contains(kind)) {
        throw new IllegalArgumentException("duplicate transport: " + kind.wireValue());
      }
      ordered.add(kind);
    }
    transports = List.copyOf(ordered);
  }

  public static EventTransportStrategy defaults() {
    return new EventTransportStrategy(
        List.of(
            EventTransportKind.WSS,
            EventTransportKind.SSE,
            EventTransportKind.WEBHOOK,
            EventTransportKind.PULL));
  }

  public static EventTransportStrategy fromWireValues(List<String> values) {
    if (values == null) {
      throw new IllegalArgumentException("transports must not be null");
    }
    List<EventTransportKind> kinds = new ArrayList<>();
    for (String value : values) {
      kinds.add(EventTransportKind.fromWire(value));
    }
    return new EventTransportStrategy(kinds);
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("transports", transports.stream().map(EventTransportKind::wireValue).toList());
    return fields;
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public static EventTransportStrategy fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static EventTransportStrategy fromObject(JsonObject object) {
    return fromWireValues(object.requireStringList("transports"));
  }
}
