package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Service tunnel strategy: an ordered preference list of concrete providers, or auto (empty list)
 * for the phone to pick from all registered providers, together with the service constraints.
 */
public record ProviderStrategy(List<TunnelProvider> preferences, ProviderConstraints constraints) {

  public ProviderStrategy {
    if (preferences == null) {
      throw new IllegalArgumentException("preferences must not be null");
    }
    if (constraints == null) {
      throw new IllegalArgumentException("constraints must not be null");
    }
    List<TunnelProvider> ordered = new ArrayList<>();
    for (TunnelProvider provider : preferences) {
      requireConcrete(provider);
      if (ordered.contains(provider)) {
        throw new IllegalArgumentException("duplicate preference: " + provider.wireValue());
      }
      ordered.add(provider);
    }
    preferences = List.copyOf(ordered);
  }

  public static ProviderStrategy auto(ProviderConstraints constraints) {
    return new ProviderStrategy(List.of(), constraints);
  }

  public boolean isAuto() {
    return preferences.isEmpty();
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("prefer", preferences.stream().map(TunnelProvider::wireValue).toList());
    fields.put("constraints", constraints.toFields());
    return fields;
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public static ProviderStrategy fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static ProviderStrategy fromObject(JsonObject object) {
    List<TunnelProvider> preferences = new ArrayList<>();
    for (String provider : object.optionalStringList("prefer")) {
      preferences.add(TunnelProvider.fromWire(provider));
    }
    ProviderConstraints constraints =
        ProviderConstraints.fromObject(JsonObject.of(object.optionalObject("constraints")));
    return new ProviderStrategy(preferences, constraints);
  }

  private static void requireConcrete(TunnelProvider provider) {
    if (provider == null) {
      throw new IllegalArgumentException("preference must not be null");
    }
    if (provider == TunnelProvider.AUTO) {
      throw new IllegalArgumentException("AUTO is not a concrete tunnel provider preference");
    }
  }
}
