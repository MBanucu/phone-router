package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Per-surface ordered auth provider selection; every surface must declare a strategy. */
public record AuthSelectionConfig(Map<AuthSurface, AuthStrategy> strategies) {

  public AuthSelectionConfig {
    if (strategies == null) {
      throw new IllegalArgumentException("strategies must not be null");
    }
    Map<AuthSurface, AuthStrategy> ordered = new EnumMap<>(AuthSurface.class);
    for (AuthSurface surface : AuthSurface.values()) {
      AuthStrategy strategy = strategies.get(surface);
      if (strategy == null) {
        throw new IllegalArgumentException("missing auth surface: " + surface.wireValue());
      }
      ordered.put(surface, strategy);
    }
    strategies = Collections.unmodifiableMap(ordered);
  }

  public static AuthSelectionConfig defaults() {
    Map<AuthSurface, AuthStrategy> strategies = new EnumMap<>(AuthSurface.class);
    strategies.put(AuthSurface.ADMIN, new AuthStrategy(java.util.List.of(AuthProviderKind.BEARER)));
    strategies.put(
        AuthSurface.DIRECTORY,
        new AuthStrategy(java.util.List.of(AuthProviderKind.DIRECTORY_LOGIN)));
    strategies.put(AuthSurface.AGENT, new AuthStrategy(java.util.List.of(AuthProviderKind.BEARER)));
    strategies.put(
        AuthSurface.EVENTS, new AuthStrategy(java.util.List.of(AuthProviderKind.BEARER)));
    strategies.put(
        AuthSurface.RESOLVE,
        new AuthStrategy(
            java.util.List.of(AuthProviderKind.BEARER, AuthProviderKind.DIRECTORY_LOGIN)));
    return new AuthSelectionConfig(strategies);
  }

  public AuthStrategy strategyFor(AuthSurface surface) {
    if (surface == null) {
      throw new IllegalArgumentException("surface must not be null");
    }
    return strategies.get(surface);
  }

  public AuthSelectionConfig withStrategy(AuthSurface surface, AuthStrategy strategy) {
    if (surface == null) {
      throw new IllegalArgumentException("surface must not be null");
    }
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    Map<AuthSurface, AuthStrategy> updated = new EnumMap<>(strategies);
    updated.put(surface, strategy);
    return new AuthSelectionConfig(updated);
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    for (AuthSurface surface : AuthSurface.values()) {
      fields.put(
          surface.wireValue(),
          strategies.get(surface).providers().stream().map(AuthProviderKind::wireValue).toList());
    }
    return fields;
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public static AuthSelectionConfig fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static AuthSelectionConfig fromObject(JsonObject object) {
    if (object == null) {
      throw new IllegalArgumentException("object must not be null");
    }
    Map<AuthSurface, AuthStrategy> strategies = new EnumMap<>(AuthSurface.class);
    for (AuthSurface surface : AuthSurface.values()) {
      strategies.put(
          surface, AuthStrategy.fromWireValues(object.requireStringList(surface.wireValue())));
    }
    return new AuthSelectionConfig(strategies);
  }
}
