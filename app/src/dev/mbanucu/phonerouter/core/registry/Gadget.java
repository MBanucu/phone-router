package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** A gadget allowed to register endpoints, with its token hash stored at rest. */
public record Gadget(String name, Provider provider, Optional<String> tokenHash) {

  public Gadget {
    RegistryValidation.requireText(name, "name");
    RegistryValidation.requirePresent(provider, "provider");
    RegistryValidation.requirePresent(tokenHash, "tokenHash");
    tokenHash.ifPresent(hash -> RegistryValidation.requireText(hash, "tokenHash"));
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("name", name);
    fields.put("provider", provider.wireValue());
    // The token hash stays at rest; admin responses must never expose it.
    return Json.stringify(fields);
  }

  public static Gadget fromJson(String json) {
    JsonObject object = JsonObject.parse(json);
    return new Gadget(
        object.requireString("name"),
        Provider.fromWire(object.requireString("provider")),
        object.optionalString("tokenHash"));
  }
}
