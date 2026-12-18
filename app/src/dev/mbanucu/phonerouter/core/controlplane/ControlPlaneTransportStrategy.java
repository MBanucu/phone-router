package dev.mbanucu.phonerouter.core.controlplane;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ordered control-plane transport preference: selection walks the list and falls back to the next
 * viable transport. The default chain is ngrok, cloudflare-quick, tailscale-serve, direct-lan.
 */
public record ControlPlaneTransportStrategy(List<ControlPlaneTransportKind> transports) {

  public ControlPlaneTransportStrategy {
    if (transports == null) {
      throw new IllegalArgumentException("transports must not be null");
    }
    if (transports.isEmpty()) {
      throw new IllegalArgumentException("transports must not be empty");
    }
    List<ControlPlaneTransportKind> ordered = new ArrayList<>();
    for (ControlPlaneTransportKind kind : transports) {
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

  public static ControlPlaneTransportStrategy defaults() {
    return new ControlPlaneTransportStrategy(
        List.of(
            ControlPlaneTransportKind.NGROK,
            ControlPlaneTransportKind.CLOUDFLARE_QUICK,
            ControlPlaneTransportKind.TAILSCALE_SERVE,
            ControlPlaneTransportKind.DIRECT_LAN));
  }

  public static ControlPlaneTransportStrategy fromWireValues(List<String> values) {
    if (values == null) {
      throw new IllegalArgumentException("transports must not be null");
    }
    List<ControlPlaneTransportKind> kinds = new ArrayList<>();
    for (String value : values) {
      kinds.add(ControlPlaneTransportKind.fromWire(value));
    }
    return new ControlPlaneTransportStrategy(kinds);
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put(
        "transports", transports.stream().map(ControlPlaneTransportKind::wireValue).toList());
    return fields;
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public static ControlPlaneTransportStrategy fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static ControlPlaneTransportStrategy fromObject(JsonObject object) {
    return fromWireValues(object.requireStringList("transports"));
  }
}
