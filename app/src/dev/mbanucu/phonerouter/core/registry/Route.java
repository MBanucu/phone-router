package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;

/** One directory route: where a service name points and how it is resolved. */
public record Route(
    String name,
    Provider provider,
    Protocol protocol,
    String publicPath,
    String upstream,
    AuthMode auth,
    RouteStatus status,
    TunnelProvider tunnelProvider,
    ResolutionMode resolution,
    TunnelOwner tunnelOwner,
    UpdateMode updateMode,
    HandoverMode handoverMode,
    ShortcutMode shortcutMode,
    String notes) {

  public Route {
    RegistryValidation.requireText(name, "name");
    RegistryValidation.requirePresent(provider, "provider");
    RegistryValidation.requirePresent(protocol, "protocol");
    RegistryValidation.requireText(publicPath, "publicPath");
    if (!publicPath.startsWith("/")) {
      throw new IllegalArgumentException("publicPath must start with /: " + publicPath);
    }
    RegistryValidation.requireText(upstream, "upstream");
    RegistryValidation.requirePresent(auth, "auth");
    RegistryValidation.requirePresent(status, "status");
    RegistryValidation.requirePresent(tunnelProvider, "tunnelProvider");
    RegistryValidation.requirePresent(resolution, "resolution");
    RegistryValidation.requirePresent(tunnelOwner, "tunnelOwner");
    RegistryValidation.requirePresent(updateMode, "updateMode");
    RegistryValidation.requirePresent(handoverMode, "handoverMode");
    RegistryValidation.requirePresent(shortcutMode, "shortcutMode");
    RegistryValidation.requirePresent(notes, "notes");
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("name", name);
    fields.put("provider", provider.wireValue());
    fields.put("protocol", protocol.wireValue());
    fields.put("publicPath", publicPath);
    fields.put("upstream", upstream);
    fields.put("auth", auth.wireValue());
    fields.put("status", status.wireValue());
    fields.put("tunnelProvider", tunnelProvider.wireValue());
    fields.put("resolution", resolution.wireValue());
    fields.put("tunnelOwner", tunnelOwner.wireValue());
    fields.put("updateMode", updateMode.wireValue());
    fields.put("handoverMode", handoverMode.wireValue());
    fields.put("shortcutMode", shortcutMode.wireValue());
    fields.put("notes", notes);
    return Json.stringify(fields);
  }

  public static Route fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static Route fromObject(JsonObject object) {
    return new Route(
        object.requireString("name"),
        Provider.fromWire(object.requireString("provider")),
        Protocol.fromWire(object.requireString("protocol")),
        object.requireString("publicPath"),
        object.requireString("upstream"),
        AuthMode.fromWire(object.requireString("auth")),
        RouteStatus.fromWire(object.requireString("status")),
        TunnelProvider.fromWire(object.requireString("tunnelProvider")),
        ResolutionMode.fromWire(object.requireString("resolution")),
        TunnelOwner.fromWire(object.requireString("tunnelOwner")),
        UpdateMode.fromWire(object.requireString("updateMode")),
        HandoverMode.fromWire(object.requireString("handoverMode")),
        ShortcutMode.fromWire(object.requireString("shortcutMode")),
        object.optionalString("notes").orElse(""));
  }
}
