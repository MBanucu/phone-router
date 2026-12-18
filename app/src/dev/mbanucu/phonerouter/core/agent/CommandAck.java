package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Acknowledgement an owner sends over the agent socket when it accepts a command. */
public record CommandAck(String commandId, String service) {
  public static final String MESSAGE_TYPE = "command.ack";

  public CommandAck {
    requireText(commandId, "commandId");
    requireText(service, "service");
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", MESSAGE_TYPE);
    fields.put("commandId", commandId);
    fields.put("service", service);
    return Json.stringify(fields);
  }

  public static CommandAck fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static CommandAck fromObject(JsonObject object) {
    String messageType = object.requireString("type");
    if (!MESSAGE_TYPE.equals(messageType)) {
      throw new IllegalArgumentException("type must be " + MESSAGE_TYPE + ": " + messageType);
    }
    return new CommandAck(object.requireString("commandId"), object.requireString("service"));
  }

  /**
   * Reads a text message as an ACK when it is a JSON object with the ACK message type; returns
   * empty for any other message so the socket keeps serving its other frames.
   */
  public static Optional<CommandAck> parseIfPresent(String json) {
    JsonObject object;
    try {
      object = JsonObject.parse(json);
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
    Optional<String> messageType = object.optionalString("type");
    if (messageType.isEmpty() || !MESSAGE_TYPE.equals(messageType.get())) {
      return Optional.empty();
    }
    return Optional.of(fromObject(object));
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
