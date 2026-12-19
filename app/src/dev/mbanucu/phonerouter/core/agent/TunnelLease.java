package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.lease.ProviderTemplate;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admission lease granted to a gadget: next generation, rotation deadline, and optionally the
 * directory-armed provider order, argv templates and rotation ownership.
 */
public record TunnelLease(
    String leaseId,
    long generation,
    long rotateBy,
    List<TunnelProvider> providers,
    List<ProviderTemplate> templates,
    boolean directoryRotation) {

  public TunnelLease {
    requireText(leaseId, "leaseId");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    if (rotateBy < 0) {
      throw new IllegalArgumentException("rotateBy must not be negative: " + rotateBy);
    }
    providers = requireProviders(providers);
    templates = requireTemplates(templates);
    requireConsistentArms(providers, templates);
  }

  public TunnelLease(String leaseId, long generation, long rotateBy) {
    this(leaseId, generation, rotateBy, List.of(), List.of(), false);
  }

  public TunnelLease withArmed(
      List<TunnelProvider> armedProviders,
      List<ProviderTemplate> armedTemplates,
      boolean armedDirectoryRotation) {
    return new TunnelLease(
        leaseId, generation, rotateBy, armedProviders, armedTemplates, armedDirectoryRotation);
  }

  public String toJson() {
    return Json.stringify(toFields());
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("leaseId", leaseId);
    fields.put("generation", generation);
    fields.put("rotateBy", rotateBy);
    if (!providers.isEmpty()) {
      fields.put("providers", providers.stream().map(TunnelProvider::wireValue).toList());
    }
    if (!templates.isEmpty()) {
      fields.put("templates", templates.stream().map(ProviderTemplate::toFields).toList());
    }
    if (directoryRotation) {
      fields.put("directoryRotation", true);
    }
    return fields;
  }

  public static TunnelLease fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static TunnelLease fromObject(JsonObject object) {
    List<TunnelProvider> providers = new ArrayList<>();
    for (String provider : object.optionalStringList("providers")) {
      providers.add(TunnelProvider.fromWire(provider));
    }
    List<ProviderTemplate> templates = new ArrayList<>();
    for (JsonObject template : object.optionalObjectList("templates")) {
      templates.add(ProviderTemplate.fromObject(template));
    }
    return new TunnelLease(
        object.requireString("leaseId"),
        object.requireLong("generation"),
        object.requireLong("rotateBy"),
        providers,
        templates,
        object.optionalBoolean("directoryRotation").orElse(false));
  }

  private static List<TunnelProvider> requireProviders(List<TunnelProvider> providers) {
    if (providers == null) {
      throw new IllegalArgumentException("providers must not be null");
    }
    List<TunnelProvider> ordered = new ArrayList<>();
    for (TunnelProvider provider : providers) {
      if (provider == null) {
        throw new IllegalArgumentException("providers must not contain null");
      }
      if (provider == TunnelProvider.AUTO) {
        throw new IllegalArgumentException("AUTO is not a concrete tunnel provider");
      }
      if (ordered.contains(provider)) {
        throw new IllegalArgumentException("duplicate provider: " + provider.wireValue());
      }
      ordered.add(provider);
    }
    return List.copyOf(ordered);
  }

  private static List<ProviderTemplate> requireTemplates(List<ProviderTemplate> templates) {
    if (templates == null) {
      throw new IllegalArgumentException("templates must not be null");
    }
    List<ProviderTemplate> ordered = new ArrayList<>();
    for (ProviderTemplate template : templates) {
      if (template == null) {
        throw new IllegalArgumentException("templates must not contain null");
      }
      ordered.add(template);
    }
    return List.copyOf(ordered);
  }

  private static void requireConsistentArms(
      List<TunnelProvider> providers, List<ProviderTemplate> templates) {
    if (templates.isEmpty()) {
      return;
    }
    if (providers.isEmpty()) {
      throw new IllegalArgumentException("templates require providers");
    }
    List<TunnelProvider> templateProviders =
        templates.stream().map(ProviderTemplate::provider).toList();
    if (!providers.equals(templateProviders)) {
      throw new IllegalArgumentException("providers must match template order");
    }
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
