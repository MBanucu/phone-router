package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Provider quota reading attached to a graph arrow, with its source label and optional error. */
public record GraphQuota(String source, List<GraphQuotaMetric> metrics, Optional<String> error) {

  public GraphQuota {
    RegistryValidation.requireText(source, "source");
    GraphValidation.require(metrics, "metrics");
    if (metrics.isEmpty()) {
      throw new IllegalArgumentException("metrics must not be empty");
    }
    metrics = List.copyOf(metrics);
    GraphValidation.require(error, "error");
    error.ifPresent(value -> RegistryValidation.requireText(value, "error"));
  }

  /** Maps the ngrok quota meter to the provider-neutral graph quota model. */
  public static GraphQuota fromNgrokMeter(NgrokQuotaMeter meter) {
    GraphValidation.require(meter, "meter");
    List<GraphQuotaMetric> metrics = new ArrayList<>();
    if (meter.accountUsage().isPresent()) {
      NgrokAccountUsage usage = meter.accountUsage().orElseThrow();
      metrics.add(
          new GraphQuotaMetric("http_requests", usage.httpRequests(), usage.httpRequestLimit()));
      metrics.add(new GraphQuotaMetric("bytes_out", usage.bytesOut(), usage.byteLimit()));
      metrics.add(
          new GraphQuotaMetric(
              "tcp_connections", usage.tcpConnections(), usage.tcpConnectionLimit()));
    } else {
      NgrokQuotaSnapshot local = meter.localCount();
      metrics.add(
          new GraphQuotaMetric(
              "http_requests", local.requests(), NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT));
      metrics.add(
          new GraphQuotaMetric("bytes_out", local.bytes(), NgrokQuotaSnapshot.MONTHLY_BYTE_LIMIT));
    }
    String source = meter.source().name().toLowerCase(Locale.ROOT);
    return new GraphQuota(source, metrics, meter.fetchError());
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("source", source);
    fields.put("metrics", metrics.stream().map(GraphQuotaMetric::toFields).toList());
    error.ifPresent(value -> fields.put("error", value));
    return fields;
  }

  public String toJson() {
    return Json.stringify(toFields());
  }
}
