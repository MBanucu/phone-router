package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.json.Json;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses ngrok MCP usage/limits tool payloads (JSON, structuredContent or text reports). */
final class NgrokUsageParser {
  private enum Metric {
    HTTP_REQUESTS,
    BYTES_OUT,
    TCP_CONNECTIONS
  }

  private static final Set<String> USED_KEYS =
      Set.of(
          "used",
          "currentusage",
          "current",
          "usage",
          "count",
          "value",
          "quantity",
          "consumption",
          "spent",
          "actual",
          "amount");
  private static final Set<String> LIMIT_KEYS =
      Set.of(
          "limit",
          "cap",
          "maximum",
          "max",
          "quota",
          "allowed",
          "planlimit",
          "included",
          "total",
          "ceiling");
  private static final Set<String> IDENTITY_KEYS =
      Set.of(
          "name", "id", "metric", "resource", "kind", "type", "label", "limitname", "metricname");
  private static final Set<String> UNIT_KEYS = Set.of("unit", "units");
  private static final List<String> NUMBER_KEYS =
      List.of(
          "value",
          "amount",
          "quantity",
          "count",
          "number",
          "used",
          "currentusage",
          "current",
          "usage",
          "limit",
          "total");
  private static final Pattern NUMBER_UNIT =
      Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)\\s*([A-Za-z]*)$");
  private static final Pattern PAIR_LINE =
      Pattern.compile(
          "(?i)([a-z][a-z0-9 /_-]{0,60}?)\\s*(?::|\\|)\\s*"
              + "([0-9][0-9.,]*\\s*(?:[KMGT]?i?B)?)\\s*(?:/|\\bof\\b)\\s*"
              + "([0-9][0-9.,]*\\s*(?:[KMGT]?i?B)?)");
  private static final Pattern TABLE_ROW =
      Pattern.compile(
          "^\\s*\\|?\\s*([a-z][a-z0-9 /_-]{0,60}?)\\s*\\|\\s*"
              + "([0-9][0-9.,]*\\s*(?:[KMGT]?i?B)?)\\s*\\|\\s*"
              + "([0-9][0-9.,]*\\s*(?:[KMGT]?i?B)?)\\s*\\|?\\s*$");

  private NgrokUsageParser() {}

  static NgrokAccountUsage parse(Object usageResult, Object limitsResult) {
    Accumulator accumulator = new Accumulator();
    parseToolResult(usageResult, false, accumulator);
    parseToolResult(limitsResult, true, accumulator);
    return accumulator.build();
  }

  private static void parseToolResult(Object result, boolean preferLimits, Accumulator acc) {
    if (result == null) {
      return;
    }
    parseNode(result, null, preferLimits, acc);
    if (result instanceof Map<?, ?> map) {
      parseContent(map.get("content"), preferLimits, acc);
    }
  }

  private static void parseContent(Object content, boolean preferLimits, Accumulator acc) {
    if (!(content instanceof List<?> items)) {
      return;
    }
    for (Object item : items) {
      if (!(item instanceof Map<?, ?> map)) {
        continue;
      }
      Object text = map.get("text");
      if (!(text instanceof String textValue)) {
        continue;
      }
      String stripped = textValue.strip();
      if (stripped.startsWith("{") || stripped.startsWith("[")) {
        try {
          parseNode(Json.parse(stripped), null, preferLimits, acc);
          continue;
        } catch (RuntimeException notJson) {
          // Fall through to plain-text report parsing.
        }
      }
      parseText(textValue, preferLimits, acc);
    }
  }

  private static void parseText(String text, boolean preferLimits, Accumulator acc) {
    Metric activeMetric = null;
    for (String rawLine : text.split("\\r?\\n")) {
      if (rawLine.isBlank()) {
        activeMetric = null;
        continue;
      }
      Matcher pair = PAIR_LINE.matcher(rawLine);
      if (pair.find()) {
        recordPair(pair.group(1), pair.group(2), pair.group(3), preferLimits, acc);
        continue;
      }
      Matcher row = TABLE_ROW.matcher(rawLine);
      if (row.matches()) {
        recordPair(row.group(1), row.group(2), row.group(3), preferLimits, acc);
        continue;
      }
      activeMetric = parseKeyValueLine(rawLine, activeMetric, preferLimits, acc);
    }
  }

  private static Metric parseKeyValueLine(
      String rawLine, Metric activeMetric, boolean preferLimits, Accumulator acc) {
    String line = rawLine.strip();
    boolean bullet = line.startsWith("- ");
    if (bullet) {
      line = line.substring(2).strip();
    }
    if (line.startsWith("#")) {
      return activeMetric;
    }
    int colon = line.indexOf(':');
    if (colon <= 0) {
      return peekIndent(rawLine) == 0 && !bullet ? null : activeMetric;
    }
    String key = normalize(line.substring(0, colon));
    String value = line.substring(colon + 1).strip();
    if (key.equals("name")) {
      return classify(value);
    }
    if (activeMetric == null && value.isEmpty() && !key.isEmpty()) {
      Metric named = classify(key);
      if (named != null) {
        return named;
      }
    }
    if (activeMetric != null && USED_KEYS.contains(key)) {
      Long parsed = parseNumberString(value, activeMetric, "");
      if (parsed != null) {
        acc.setUsed(activeMetric, parsed);
      }
    } else if (activeMetric != null && LIMIT_KEYS.contains(key)) {
      Long parsed = parseNumberString(value, activeMetric, "");
      if (parsed != null) {
        acc.setLimit(activeMetric, parsed, preferLimits);
      }
    }
    if (peekIndent(rawLine) == 0 && !bullet) {
      return null;
    }
    return activeMetric;
  }

  private static int peekIndent(String rawLine) {
    int indent = 0;
    while (indent < rawLine.length() && rawLine.charAt(indent) == ' ') {
      indent++;
    }
    return indent;
  }

  private static void recordPair(
      String label, String used, String limit, boolean preferLimits, Accumulator acc) {
    Metric metric = classify(label);
    if (metric == null) {
      return;
    }
    Long usedValue = parseNumberString(used, metric, "");
    Long limitValue = parseNumberString(limit, metric, "");
    if (usedValue != null) {
      acc.setUsed(metric, usedValue);
    }
    if (limitValue != null) {
      acc.setLimit(metric, limitValue, preferLimits);
    }
  }

  private static void parseNode(
      Object node, Metric contextMetric, boolean preferLimits, Accumulator acc) {
    if (node instanceof Map<?, ?> map) {
      Metric identified = identifyMapMetric(map);
      if (identified != null) {
        parseMetricMap(identified, map, preferLimits, acc);
      }
      if (contextMetric != null) {
        parseMetricMap(contextMetric, map, preferLimits, acc);
      }
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (!(entry.getKey() instanceof String key)) {
          continue;
        }
        Metric metric = classify(key);
        Object value = entry.getValue();
        if (metric != null) {
          parseMetricValue(metric, value, preferLimits, acc);
        }
        if (value instanceof Map<?, ?> || value instanceof List<?>) {
          parseNode(value, metric, preferLimits, acc);
        }
      }
    } else if (node instanceof List<?> list) {
      for (Object item : list) {
        parseNode(item, contextMetric, preferLimits, acc);
      }
    }
  }

  private static Metric identifyMapMetric(Map<?, ?> map) {
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof String value)) {
        continue;
      }
      if (IDENTITY_KEYS.contains(normalize(key))) {
        Metric metric = classify(value);
        if (metric != null) {
          return metric;
        }
      }
    }
    return null;
  }

  private static void parseMetricValue(
      Metric metric, Object value, boolean preferLimits, Accumulator acc) {
    if (value instanceof Map<?, ?> map) {
      parseMetricMap(metric, map, preferLimits, acc);
    } else if (value instanceof List<?> list) {
      for (Object item : list) {
        parseMetricValue(metric, item, preferLimits, acc);
      }
    } else if (value instanceof Number number) {
      Long parsed = numberAsLong(number.doubleValue());
      if (parsed != null) {
        acc.setUsed(metric, parsed);
      }
    } else if (value instanceof String text) {
      parsePairString(metric, text, preferLimits, acc);
    }
  }

  private static void parseMetricMap(
      Metric metric, Map<?, ?> map, boolean preferLimits, Accumulator acc) {
    String unit = stringValueForKeys(map, UNIT_KEYS);
    Long used = null;
    Long limit = null;
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key)) {
        continue;
      }
      String normalized = normalize(key);
      if (used == null && USED_KEYS.contains(normalized)) {
        Long value = numberNode(entry.getValue(), metric, unit);
        if (value != null) {
          used = value;
        }
      }
      if (limit == null && LIMIT_KEYS.contains(normalized)) {
        Long value = numberNode(entry.getValue(), metric, unit);
        if (value != null) {
          limit = value;
        }
      }
    }
    if (used != null) {
      acc.setUsed(metric, used);
    }
    if (limit != null) {
      acc.setLimit(metric, limit, preferLimits);
    }
  }

  private static String stringValueForKeys(Map<?, ?> map, Set<String> keys) {
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      if (!(entry.getKey() instanceof String key)
          || !keys.contains(normalize(key))
          || !(entry.getValue() instanceof String value)) {
        continue;
      }
      return value;
    }
    return "";
  }

  private static Long numberNode(Object node, Metric metric, String inheritedUnit) {
    if (node instanceof Number number) {
      return numberAsLong(number.doubleValue());
    }
    if (node instanceof String text) {
      return parseNumberString(text, metric, inheritedUnit);
    }
    if (node instanceof Map<?, ?> map) {
      String unit = inheritedUnit == null ? "" : inheritedUnit;
      String explicitUnit = stringValueForKeys(map, UNIT_KEYS);
      if (!explicitUnit.isBlank()) {
        unit = explicitUnit;
      }
      for (String key : NUMBER_KEYS) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
          if (entry.getKey() instanceof String actual && normalize(actual).equals(key)) {
            Long parsed = numberNode(entry.getValue(), metric, unit);
            if (parsed != null) {
              return parsed;
            }
          }
        }
      }
    }
    if (node instanceof List<?> list) {
      for (Object item : list) {
        Long parsed = numberNode(item, metric, inheritedUnit);
        if (parsed != null) {
          return parsed;
        }
      }
    }
    return null;
  }

  private static void parsePairString(
      Metric metric, String raw, boolean preferLimits, Accumulator acc) {
    String text = raw.strip();
    int slash = text.indexOf('/');
    if (slash >= 0) {
      setPair(metric, text.substring(0, slash), text.substring(slash + 1), preferLimits, acc);
      return;
    }
    Matcher of = Pattern.compile("(?i)\\s+of\\s+").matcher(text);
    if (of.find()) {
      setPair(metric, text.substring(0, of.start()), text.substring(of.end()), preferLimits, acc);
      return;
    }
    Long used = parseNumberString(text, metric, "");
    if (used != null) {
      acc.setUsed(metric, used);
    }
  }

  private static void setPair(
      Metric metric, String usedText, String limitText, boolean preferLimits, Accumulator acc) {
    Long used = parseNumberString(usedText, metric, "");
    Long limit = parseNumberString(limitText, metric, "");
    if (used != null) {
      acc.setUsed(metric, used);
    }
    if (limit != null) {
      acc.setLimit(metric, limit, preferLimits);
    }
  }

  private static Long parseNumberString(String raw, Metric metric, String inheritedUnit) {
    String cleaned = raw.strip().replace(",", "");
    Matcher matcher = NUMBER_UNIT.matcher(cleaned);
    if (!matcher.matches()) {
      return null;
    }
    double value;
    try {
      value = Double.parseDouble(matcher.group(1));
    } catch (NumberFormatException error) {
      return null;
    }
    String unit = matcher.group(2).isBlank() ? inheritedUnit : matcher.group(2);
    Double scaled = scaleUnit(value, unit, metric);
    return scaled == null ? null : numberAsLong(scaled);
  }

  private static Double scaleUnit(double value, String rawUnit, Metric metric) {
    if (metric != Metric.BYTES_OUT || rawUnit == null || rawUnit.isBlank()) {
      return value;
    }
    return switch (rawUnit.toLowerCase(Locale.ROOT)) {
      case "b", "byte", "bytes" -> value;
      case "kb" -> value * 1_000d;
      case "kib" -> value * 1_024d;
      case "mb" -> value * 1_000_000d;
      case "mib" -> value * 1_048_576d;
      case "gb" -> value * 1_000_000_000d;
      case "gib" -> value * 1_073_741_824d;
      case "tb" -> value * 1_000_000_000_000d;
      case "tib" -> value * 1_099_511_627_776d;
      default -> null;
    };
  }

  private static Long numberAsLong(double value) {
    if (!Double.isFinite(value) || value < 0 || value > Long.MAX_VALUE) {
      return null;
    }
    return Math.round(value);
  }

  static Metric classify(String raw) {
    if (raw == null) {
      return null;
    }
    String normalized = normalize(raw);
    if (normalized.isEmpty()
        || normalized.contains("rate")
        || normalized.contains("perminute")
        || normalized.contains("persecond")) {
      return null;
    }
    if (normalized.contains("tcp") && normalized.contains("connection")) {
      return Metric.TCP_CONNECTIONS;
    }
    boolean transfer =
        normalized.contains("transfer")
            || normalized.contains("bandwidth")
            || normalized.contains("egress");
    if (transfer) {
      if (normalized.contains("inbound")
          || normalized.contains("transferin")
          || normalized.contains("datain")
          || normalized.contains("bytesin")
          || normalized.contains("ingress")) {
        return null;
      }
      return Metric.BYTES_OUT;
    }
    if (normalized.contains("bytes")
        && (normalized.contains("out")
            || normalized.contains("outbound")
            || normalized.contains("egress"))) {
      return Metric.BYTES_OUT;
    }
    if (normalized.contains("request")
        && (normalized.contains("http")
            || normalized.equals("requests")
            || normalized.equals("requestsmonth")
            || normalized.contains("httpsrequests"))) {
      return Metric.HTTP_REQUESTS;
    }
    return null;
  }

  private static String normalize(String raw) {
    StringBuilder output = new StringBuilder(raw.length());
    for (int index = 0; index < raw.length(); index++) {
      char current = Character.toLowerCase(raw.charAt(index));
      if ((current >= 'a' && current <= 'z') || (current >= '0' && current <= '9')) {
        output.append(current);
      }
    }
    return output.toString();
  }

  private static final class Accumulator {
    private long httpRequests = -1;
    private long httpLimit = -1;
    private long bytesOut = -1;
    private long byteLimit = -1;
    private long tcpConnections = -1;
    private long tcpLimit = -1;

    void setUsed(Metric metric, long value) {
      if (value < 0) {
        return;
      }
      switch (metric) {
        case HTTP_REQUESTS -> httpRequests = setFirst(httpRequests, value);
        case BYTES_OUT -> bytesOut = setFirst(bytesOut, value);
        case TCP_CONNECTIONS -> tcpConnections = setFirst(tcpConnections, value);
      }
    }

    void setLimit(Metric metric, long value, boolean overwrite) {
      if (value <= 0) {
        return;
      }
      switch (metric) {
        case HTTP_REQUESTS -> httpLimit = overwrite || httpLimit < 0 ? value : httpLimit;
        case BYTES_OUT -> byteLimit = overwrite || byteLimit < 0 ? value : byteLimit;
        case TCP_CONNECTIONS -> tcpLimit = overwrite || tcpLimit < 0 ? value : tcpLimit;
      }
    }

    NgrokAccountUsage build() {
      if (httpRequests < 0 || bytesOut < 0) {
        throw new IllegalArgumentException("missing ngrok usage metrics");
      }
      return new NgrokAccountUsage(
          httpRequests,
          httpLimit > 0 ? httpLimit : NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT,
          bytesOut,
          byteLimit > 0 ? byteLimit : NgrokQuotaSnapshot.MONTHLY_BYTE_LIMIT,
          tcpConnections < 0 ? 0L : tcpConnections,
          tcpLimit > 0 ? tcpLimit : NgrokAccountUsage.DEFAULT_TCP_CONNECTION_LIMIT);
    }

    private static long setFirst(long current, long value) {
      return current < 0 ? value : current;
    }
  }
}
