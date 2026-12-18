package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;

/** One command the phone orders to a tunnel owner, with its ACK deadline. */
public record AgentCommand(String commandId, String service, CommandType type, long deadline) {
  public static final String MESSAGE_TYPE = "command";

  public AgentCommand {
    requireText(commandId, "commandId");
    requireText(service, "service");
    if (type == null) {
      throw new IllegalArgumentException("type must not be null");
    }
    if (deadline < 0) {
      throw new IllegalArgumentException("deadline must not be negative: " + deadline);
    }
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", MESSAGE_TYPE);
    fields.put("commandId", commandId);
    fields.put("command", type.wireValue());
    fields.put("service", service);
    fields.put("deadline", deadline);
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
    return new AgentCommand(
        object.requireString("commandId"),
        object.requireString("service"),
        CommandType.fromWire(object.requireString("command")),
        object.requireLong("deadline"));
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
