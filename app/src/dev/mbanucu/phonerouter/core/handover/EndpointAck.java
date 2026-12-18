package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Acknowledgement a subscriber sends over /_events after applying the new endpoint. */
public record EndpointAck(String handoverId, String service, int activeSessionsOnOld) {
  public static final String MESSAGE_TYPE = "endpoint.ack";

  public EndpointAck {
    requireText(handoverId, "handoverId");
    requireText(service, "service");
    if (activeSessionsOnOld < 0) {
      throw new IllegalArgumentException(
          "activeSessionsOnOld must not be negative: " + activeSessionsOnOld);
    }
  }

  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", MESSAGE_TYPE);
    fields.put("handoverId", handoverId);
    fields.put("service", service);
    fields.put("activeSessionsOnOld", activeSessionsOnOld);
    return Json.stringify(fields);
  }

  public static EndpointAck fromJson(String json) {
    return fromObject(JsonObject.parse(json));
  }

  public static EndpointAck fromObject(JsonObject object) {
    String messageType = object.requireString("type");
    if (!MESSAGE_TYPE.equals(messageType)) {
      throw new IllegalArgumentException("type must be " + MESSAGE_TYPE + ": " + messageType);
    }
    long activeSessions = object.requireLong("activeSessionsOnOld");
    if (activeSessions < 0 || activeSessions > Integer.MAX_VALUE) {
      throw new IllegalArgumentException(
          "activeSessionsOnOld must be a non-negative integer: " + activeSessions);
    }
    return new EndpointAck(
        object.requireString("handoverId"), object.requireString("service"), (int) activeSessions);
  }

  /**
   * Reads a text message as a handover ACK when it is a JSON object with the ACK message type;
   * returns empty for other messages so the event socket keeps serving its frames.
   */
  public static Optional<EndpointAck> parseIfPresent(String json) {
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
