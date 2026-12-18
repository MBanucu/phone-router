package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One command the phone orders to a tunnel owner, with its ACK deadline. */
public record AgentCommand(
    String commandId,
    String service,
    CommandType type,
    long deadline,
    List<TunnelProvider> providerOrder) {

  public static final String MESSAGE_TYPE = "command";

  public AgentCommand(String commandId, String service, CommandType type, long deadline) {
    this(commandId, service, type, deadline, List.of());
  }

  public AgentCommand {
    requireText(commandId, "commandId");
    requireText(service, "service");
    if (type == null) {
      throw new IllegalArgumentException("type must not be null");
    }
    if (deadline < 0) {
      throw new IllegalArgumentException("deadline must not be negative: " + deadline);
    }
    providerOrder = validateProviderOrder(providerOrder, type);
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", MESSAGE_TYPE);
    fields.put("commandId", commandId);
    fields.put("command", type.wireValue());
    fields.put("service", service);
    fields.put("deadline", deadline);
    if (type == CommandType.SUPERVISE) {
      fields.put("providers", providerOrder.stream().map(TunnelProvider::wireValue).toList());
    }
    return Json.stringify(fields);
  }

  public static AgentCommand fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static AgentCommand fromObject(JsonObject object) {
    String messageType = object.requireString("type");
    if (!MESSAGE_TYPE.equals(messageType)) {
      throw new IllegalArgumentException("type must be " + MESSAGE_TYPE + ": " + messageType);
    }
    List<TunnelProvider> providerOrder = new ArrayList<>();
    for (String provider : object.optionalStringList("providers")) {
      providerOrder.add(TunnelProvider.fromWire(provider));
    }
    return new AgentCommand(
        object.requireString("commandId"),
        object.requireString("service"),
        CommandType.fromWire(object.requireString("command")),
        object.requireLong("deadline"),
        providerOrder);
  }

  private static List<TunnelProvider> validateProviderOrder(
      List<TunnelProvider> providerOrder, CommandType type) {
    if (providerOrder == null) {
      throw new IllegalArgumentException("providers must not be null");
    }
    List<TunnelProvider> ordered = new ArrayList<>();
    for (TunnelProvider provider : providerOrder) {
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
    if (type == CommandType.SUPERVISE && ordered.isEmpty()) {
      throw new IllegalArgumentException("providers must not be empty for supervise");
    }
    if (type != CommandType.SUPERVISE && !ordered.isEmpty()) {
      throw new IllegalArgumentException("providers is only valid for supervise");
    }
    return List.copyOf(ordered);
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
