package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Contract test keeping docs/on-demand-lease-protocol.schema.json aligned with production messages.
 */
public final class OnDemandLeaseProtocolSchemaTest {
  private static final Path SCHEMA_PATH = Path.of("docs", "on-demand-lease-protocol.schema.json");

  public static void main(String[] args) throws Exception {
    JsonObject document = JsonObject.parse(Files.readString(SCHEMA_PATH));
    assertEquals("https://json-schema.org/draft/2020-12/schema", document.requireString("$schema"));

    Map<String, Object> definitions = document.optionalObject("$defs");
    Map<String, java.util.Set<String>> expectedFields =
        Map.of(
            "leaseRequest",
            java.util.Set.of("type", "requestId", "service", "deadline"),
            "leaseResponse",
            java.util.Set.of(
                "type", "requestId", "service", "provider", "endpoint", "generation", "expiresAt"),
            "leaseError",
            java.util.Set.of("type", "requestId", "service", "code", "reason"));
    assertEquals(expectedFields.keySet(), definitions.keySet());
    for (String name : definitions.keySet()) {
      JsonObject definition = JsonObject.of(castObject(definitions.get(name)));
      assertEquals(Boolean.FALSE, definition.optionalBoolean("additionalProperties").orElse(null));
      assertEquals(expectedFields.get(name), requiredFields(definition));
    }

    Map<String, Object> limits = document.optionalObject("x-limits");
    assertEquals(
        Long.valueOf(LeaseWireValidation.MAX_IDENTIFIER_BYTES), limits.get("maxIdentifierBytes"));
    assertEquals(
        Long.valueOf(LeaseWireValidation.MAX_SERVICE_BYTES), limits.get("maxServiceBytes"));
    assertEquals(Long.valueOf(LeaseWireValidation.MAX_CODE_BYTES), limits.get("maxCodeBytes"));
    assertEquals(Long.valueOf(LeaseWireValidation.MAX_REASON_BYTES), limits.get("maxReasonBytes"));
    assertEquals(Long.valueOf(1), limits.get("minGeneration"));
    assertEquals(Long.valueOf(1), limits.get("minDeadline"));
    assertEquals(Long.valueOf(1), limits.get("minExpiresAt"));

    java.util.List<JsonObject> examples = document.requireObjectList("examples");
    assertEquals(3, examples.size());
    for (JsonObject example : examples) {
      String type = example.requireString("type");
      switch (type) {
        case OnDemandLeaseRequest.MESSAGE_TYPE -> OnDemandLeaseRequest.fromObject(example);
        case OnDemandLeaseResponse.MESSAGE_TYPE -> OnDemandLeaseResponse.fromObject(example);
        case OnDemandLeaseError.MESSAGE_TYPE -> OnDemandLeaseError.fromObject(example);
        default -> throw new AssertionError("unknown documented message type: " + type);
      }
    }
    System.out.println("PASS OnDemandLeaseProtocolSchemaTest");
  }

  private static java.util.Set<String> requiredFields(JsonObject definition) {
    return java.util.Set.copyOf(definition.requireStringList("required"));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castObject(Object value) {
    if (!(value instanceof Map<?, ?>)) {
      throw new AssertionError("schema definition is not an object: " + value);
    }
    return (Map<String, Object>) value;
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
