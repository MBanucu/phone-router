package dev.mbanucu.phonerouter.core.events;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SSE stream query: the ticket plus the same services and since cursor as the WebSocket subscribe.
 */
public record SseSubscription(String ticket, SubscribeMessage subscribe) {

  public static SseSubscription fromTarget(String target) {
    Map<String, List<String>> parameters = parseQuery(target);
    String ticket = first(parameters, "ticket");
    List<String> services = parameters.getOrDefault("service", List.of());
    Map<String, Long> since = parseSince(parameters.getOrDefault("since", List.of()));
    EventTransportStrategy transports = parseTransports(parameters.get("transports"));
    return new SseSubscription(ticket, new SubscribeMessage(services, since, transports));
  }

  private static EventTransportStrategy parseTransports(List<String> entries) {
    if (entries == null || entries.isEmpty()) {
      return EventTransportStrategy.defaults();
    }
    List<String> values = new ArrayList<>();
    for (String entry : entries) {
      for (String part : entry.split(",", -1)) {
        values.add(part.trim());
      }
    }
    return EventTransportStrategy.fromWireValues(values);
  }

  private static Map<String, Long> parseSince(List<String> entries) {
    Map<String, Long> since = new LinkedHashMap<>();
    for (String entry : entries) {
      int colon = entry.indexOf(':');
      if (colon <= 0 || colon == entry.length() - 1) {
        throw new IllegalArgumentException("since must be service:generation: " + entry);
      }
      String service = entry.substring(0, colon);
      long generation;
      try {
        generation = Long.parseLong(entry.substring(colon + 1));
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("since generation must be an integer: " + entry);
      }
      since.put(service, generation);
    }
    return since;
  }

  private static String first(Map<String, List<String>> parameters, String name) {
    List<String> values = parameters.get(name);
    return values == null || values.isEmpty() ? "" : values.get(0);
  }

  private static Map<String, List<String>> parseQuery(String target) {
    Map<String, List<String>> parameters = new LinkedHashMap<>();
    int queryStart = target.indexOf('?');
    if (queryStart < 0) {
      return parameters;
    }
    String query = target.substring(queryStart + 1);
    if (query.isEmpty()) {
      return parameters;
    }
    for (String pair : query.split("&")) {
      if (pair.isEmpty()) {
        continue;
      }
      int equals = pair.indexOf('=');
      String rawName = equals < 0 ? pair : pair.substring(0, equals);
      String rawValue = equals < 0 ? "" : pair.substring(equals + 1);
      parameters.computeIfAbsent(decode(rawName), key -> new ArrayList<>()).add(decode(rawValue));
    }
    return parameters;
  }

  private static String decode(String value) {
    try {
      return URLDecoder.decode(value, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("malformed query encoding", e);
    }
  }
}
