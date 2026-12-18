package dev.mbanucu.phonerouter.core.controlplane;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only admin status report for directory control-plane transports under /_admin. */
public final class ControlPlaneStatusEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_admin/control-plane";
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  private final ControlPlaneTransportRegistry registry;
  private final ControlPlaneTransportSelector selector;
  private final ControlPlaneTransportStrategy strategy;

  public ControlPlaneStatusEndpoint(
      ControlPlaneTransportRegistry registry, ControlPlaneTransportStrategy strategy) {
    if (registry == null) {
      throw new IllegalArgumentException("registry must not be null");
    }
    if (strategy == null) {
      throw new IllegalArgumentException("strategy must not be null");
    }
    this.registry = registry;
    this.strategy = strategy;
    this.selector = new ControlPlaneTransportSelector(registry);
  }

  @Override
  public Response handle(Request request) {
    if (!PATH.equals(request.path())) {
      return Response.text(404, "Not Found");
    }
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    ControlPlaneTransportSelection selection =
        selector.select(strategy, ControlPlaneTransportRequest.standard());
    return Response.text(200, JSON_TYPE, report(selection));
  }

  private String report(ControlPlaneTransportSelection selection) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put(
        "strategy",
        strategy.transports().stream().map(ControlPlaneTransportKind::wireValue).toList());
    fields.put(
        "selected", selection.chosen().map(transport -> transport.kind().wireValue()).orElse(null));
    fields.put("reason", selection.reason());
    List<Map<String, Object>> transports = new ArrayList<>();
    for (ControlPlaneTransport transport : registry.transports()) {
      transports.add(transportFields(transport));
    }
    fields.put("transports", transports);
    return Json.stringify(fields);
  }

  private static Map<String, Object> transportFields(ControlPlaneTransport transport) {
    ControlPlaneTransportCapabilities capabilities = transport.capabilities();
    ControlPlaneTransportStatus status = currentStatus(transport);
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("kind", transport.kind().wireValue());
    fields.put("reachability", capabilities.reachability().wireValue());
    fields.put("stableAddress", capabilities.stableAddress());
    fields.put("requiresAccount", capabilities.requiresAccount());
    fields.put("dnsPointerRequired", capabilities.dnsPointerRequired());
    fields.put("health", status.health().wireValue());
    fields.put("detail", status.detail());
    return fields;
  }

  private static ControlPlaneTransportStatus currentStatus(ControlPlaneTransport transport) {
    try {
      ControlPlaneTransportStatus status = transport.status();
      if (status == null) {
        return ControlPlaneTransportStatus.unhealthy("status error: null status");
      }
      return status;
    } catch (RuntimeException error) {
      return ControlPlaneTransportStatus.unhealthy("status error" + errorSuffix(error));
    }
  }

  private static String errorSuffix(RuntimeException error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? "" : ": " + message;
  }
}
