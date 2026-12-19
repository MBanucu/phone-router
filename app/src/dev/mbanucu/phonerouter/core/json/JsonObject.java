package dev.mbanucu.phonerouter.core.json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Typed read access to one JSON object for registry deserialization. */
public final class JsonObject {
  private final Map<String, Object> fields;

  private JsonObject(Map<String, Object> fields) {
    this.fields = fields;
  }

  public static JsonObject of(Map<String, Object> fields) {
    if (fields == null) {
      throw new IllegalArgumentException("fields must not be null");
    }
    return new JsonObject(fields);
  }

  public static JsonObject parse(String text) {
    Object parsed = Json.parse(text);
    if (!(parsed instanceof Map)) {
      throw new IllegalArgumentException("expected a JSON object");
    }
    return new JsonObject(castMap(parsed));
  }

  /** True when the field is present, even if its value is null or of the wrong type. */
  public boolean has(String name) {
    return fields.containsKey(name);
  }

  /** Rejects missing and unexpected fields so wire objects stay closed. */
  public void requireExactFields(Set<String> expected) {
    if (!fields.keySet().equals(expected)) {
      throw new IllegalArgumentException(
          "expected fields "
              + expected.stream().sorted().toList()
              + " but got "
              + fields.keySet().stream().sorted().toList());
    }
  }

  /** Field names present in this object; used for strict boundary validation. */
  public Set<String> fieldNames() {
    return Set.copyOf(fields.keySet());
  }

  public String requireString(String name) {
    Object value = requireField(name);
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(name + " must be a string");
    }
    return (String) value;
  }

  public Optional<String> optionalString(String name) {
    if (!fields.containsKey(name) || fields.get(name) == null) {
      return Optional.empty();
    }
    Object value = fields.get(name);
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(name + " must be a string");
    }
    return Optional.of((String) value);
  }

  public long requireLong(String name) {
    Object value = requireField(name);
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(name + " must be an integer");
    }
    return (Long) value;
  }

  public Optional<Long> optionalLong(String name) {
    if (!fields.containsKey(name) || fields.get(name) == null) {
      return Optional.empty();
    }
    Object value = fields.get(name);
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(name + " must be an integer");
    }
    return Optional.of((Long) value);
  }

  public Optional<Boolean> optionalBoolean(String name) {
    if (!fields.containsKey(name) || fields.get(name) == null) {
      return Optional.empty();
    }
    Object value = fields.get(name);
    if (!(value instanceof Boolean)) {
      throw new IllegalArgumentException(name + " must be a boolean");
    }
    return Optional.of((Boolean) value);
  }

  public List<String> requireStringList(String name) {
    return stringList(name, requireField(name));
  }

  public List<String> optionalStringList(String name) {
    if (!fields.containsKey(name) || fields.get(name) == null) {
      return List.of();
    }
    return stringList(name, fields.get(name));
  }

  private static List<String> stringList(String name, Object value) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException(name + " must be an array");
    }
    List<String> strings = new ArrayList<>();
    for (Object item : (List<?>) value) {
      if (!(item instanceof String)) {
        throw new IllegalArgumentException(name + " must contain strings");
      }
      strings.add((String) item);
    }
    return strings;
  }

  public Map<String, Object> optionalObject(String name) {
    if (!fields.containsKey(name) || fields.get(name) == null) {
      return Map.of();
    }
    Object value = fields.get(name);
    if (!(value instanceof Map)) {
      throw new IllegalArgumentException(name + " must be an object");
    }
    return castMap(value);
  }

  public List<JsonObject> requireObjectList(String name) {
    Object value = requireField(name);
    return objectList(name, value);
  }

  public List<JsonObject> optionalObjectList(String name) {
    if (!fields.containsKey(name) || fields.get(name) == null) {
      return List.of();
    }
    return objectList(name, fields.get(name));
  }

  private static List<JsonObject> objectList(String name, Object value) {
    if (!(value instanceof List)) {
      throw new IllegalArgumentException(name + " must be an array");
    }
    List<JsonObject> objects = new ArrayList<>();
    for (Object item : (List<?>) value) {
      if (!(item instanceof Map)) {
        throw new IllegalArgumentException(name + " must contain objects");
      }
      objects.add(new JsonObject(castMap(item)));
    }
    return objects;
  }

  private Object requireField(String name) {
    if (!fields.containsKey(name)) {
      throw new IllegalArgumentException("missing field: " + name);
    }
    Object value = fields.get(name);
    if (value == null) {
      throw new IllegalArgumentException(name + " must not be null");
    }
    return value;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMap(Object value) {
    return (Map<String, Object>) value;
  }
}
