package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One ranked network path a client can probe for a service. */
public record Candidate(CandidateKind kind, String address, long ttl, long expiresAt) {

  public Candidate {
    RegistryValidation.requirePresent(kind, "kind");
    RegistryValidation.requireAddress(address, "address");
    RegistryValidation.requireNonNegative(ttl, "ttl");
    RegistryValidation.requireNonNegative(expiresAt, "expiresAt");
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public static Candidate fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static Candidate fromObject(JsonObject object) {
    return new Candidate(
        CandidateKind.fromWire(object.requireString("kind")),
        object.requireString("address"),
        object.requireLong("ttl"),
        object.requireLong("expiresAt"));
  }

  static String listToJson(List<Candidate> candidates) {
    return Json.stringify(candidates.stream().map(Candidate::toFields).toList());
  }

  static List<Candidate> listFromJson(String json) {
    List<Candidate> candidates = new ArrayList<>();
    for (JsonObject item :
        JsonObject.parse("{\"candidates\":" + json + "}").requireObjectList("candidates")) {
      candidates.add(fromObject(item));
    }
    return List.copyOf(candidates);
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("kind", kind.wireValue());
    fields.put("address", address);
    fields.put("ttl", ttl);
    fields.put("expiresAt", expiresAt);
    return fields;
  }
}
