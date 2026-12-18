package dev.mbanucu.phonerouter.core.control;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Outcome of one shell control operation expressed as string result extras. */
public record ControlReply(boolean ok, Map<String, String> fields) {
  public ControlReply {
    Objects.requireNonNull(fields, "fields");
    Map<String, String> copy = new LinkedHashMap<>();
    for (Map.Entry<String, String> entry : fields.entrySet()) {
      String key = entry.getKey();
      String value = entry.getValue();
      if (key == null || key.isBlank()) {
        throw new IllegalArgumentException("reply field key must not be blank");
      }
      Objects.requireNonNull(value, "reply field value");
      copy.put(key, value);
    }
    fields = Collections.unmodifiableMap(copy);
  }

  public static ControlReply success(Map<String, String> fields) {
    return new ControlReply(true, fields);
  }

  public static ControlReply failure(String error) {
    return new ControlReply(false, Map.of("error", Objects.requireNonNull(error, "error")));
  }

  public Optional<String> field(String key) {
    return Optional.ofNullable(fields.get(key));
  }
}
