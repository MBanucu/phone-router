package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** One logged endpoint event with its replay sequence number. */
public record EndpointEvent(
    long seq, String type, Endpoint endpoint, long occurredAt, Optional<HandoverNotice> handover) {
  public static final String ENDPOINT_CHANGED = "endpoint.changed";
  public static final String ENDPOINT_RETIRED = "endpoint.retired";
  public static final String CANDIDATES_CHANGED = "candidates.changed";

  public EndpointEvent(long seq, String type, Endpoint endpoint, long occurredAt) {
    this(seq, type, endpoint, occurredAt, Optional.empty());
  }

  public EndpointEvent {
    if (seq < 1) {
      throw new IllegalArgumentException("seq must be at least 1: " + seq);
    }
    if (type == null || type.isBlank()) {
      throw new IllegalArgumentException("type must not be blank");
    }
    Objects.requireNonNull(endpoint, "endpoint");
    if (occurredAt < 0) {
      throw new IllegalArgumentException("occurredAt must not be negative: " + occurredAt);
    }
    Objects.requireNonNull(handover, "handover");
  }

  public String service() {
    return endpoint.service();
  }

  public long generation() {
    return endpoint.generation();
  }

  /** Same event carrying live handover metadata; the replay log keeps the endpoint change only. */
  public EndpointEvent withHandover(HandoverNotice notice) {
    Objects.requireNonNull(notice, "notice");
    return new EndpointEvent(seq, type, endpoint, occurredAt, Optional.of(notice));
  }

  /** Wire event without endpoint internals; carries seq so clients can spot duplicates. */
  public String toJson() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", type);
    fields.put("service", endpoint.service());
    fields.put("generation", endpoint.generation());
    fields.put("endpoint", endpoint.endpoint());
    fields.put("provider", endpoint.provider().wireValue());
    fields.put("issuedAt", endpoint.issuedAt());
    fields.put("expiresAt", endpoint.expiresAt());
    fields.put("health", endpoint.health().wireValue());
    endpoint.fallback().ifPresent(value -> fields.put("fallback", value));
    fields.put("candidates", endpoint.candidates().stream().map(Candidate::toFields).toList());
    fields.put("seq", seq);
    handover.ifPresent(notice -> {
      fields.put("reason", notice.reason());
      fields.put("handoverId", notice.handoverId());
      fields.put("ackRequired", notice.ackRequired());
      fields.put("ackDeadline", notice.ackDeadline());
      if (!notice.missingSubscribers().isEmpty()) {
        fields.put("missingSubscribers", notice.missingSubscribers());
      }
    });
    return Json.stringify(fields);
  }
}
