package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.SqliteManagedServiceDao;
import dev.mbanucu.phonerouter.core.tunnel.ManagedService;
import dev.mbanucu.phonerouter.core.tunnel.TunnelSupervisor;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** HTTP CRUD API for phone-managed service configs under /_admin/services. */
public final class AdminServices implements HttpServer.Handler {
  public static final String BASE_PATH = "/_admin/services";

  private final SqliteManagedServiceDao services;
  private final TunnelSupervisor supervisor;

  public AdminServices(SqliteManagedServiceDao services, TunnelSupervisor supervisor) {
    this.services = Objects.requireNonNull(services, "services");
    this.supervisor = Objects.requireNonNull(supervisor, "supervisor");
  }

  /** True when the path belongs to the phone-managed services admin API. */
  public static boolean matchesPath(String path) {
    return path.equals(BASE_PATH) || path.startsWith(BASE_PATH + "/");
  }

  @Override
  public Response handle(Request request) {
    try {
      return route(request);
    } catch (IllegalArgumentException e) {
      return Response.text(400, e.getMessage());
    }
  }

  private Response route(Request request) {
    String path = request.path();
    if (BASE_PATH.equals(path)) {
      return handleCollection(request);
    }
    if (!path.startsWith(BASE_PATH + "/")) {
      return Response.text(404, "Not Found");
    }
    String name = path.substring(BASE_PATH.length() + 1);
    if (name.isEmpty() || name.contains("/")) {
      return Response.text(404, "Not Found");
    }
    return handleItem(request.method(), name, request.bodyText());
  }

  private Response handleCollection(Request request) {
    switch (request.method()) {
      case "GET":
        return listServices();
      case "POST":
        return createService(request.bodyText());
      default:
        return AdminResponses.methodNotAllowed("GET, POST");
    }
  }

  private Response handleItem(String method, String name, String body) {
    switch (method) {
      case "GET":
        return getService(name);
      case "PUT":
        return updateService(name, body);
      case "DELETE":
        return deleteService(name);
      default:
        return AdminResponses.methodNotAllowed("GET, PUT, DELETE");
    }
  }

  private Response listServices() {
    List<String> items = services.findAll().stream().map(ManagedService::toJson).toList();
    return AdminResponses.json(200, "[" + String.join(",", items) + "]");
  }

  private Response createService(String body) {
    ManagedService config = ManagedService.fromJson(body);
    if (services.findByService(config.service()).isPresent()) {
      return Response.text(409, "service already exists: " + config.service());
    }
    services.create(config);
    try {
      supervisor.start(config);
    } catch (RuntimeException error) {
      services.delete(config.service());
      return Response.text(502, error.getMessage());
    }
    return AdminResponses.json(201, config.toJson());
  }

  private Response getService(String name) {
    Optional<ManagedService> config = services.findByService(name);
    if (config.isEmpty()) {
      return Response.text(404, "Not Found");
    }
    return AdminResponses.json(200, config.get().toJson());
  }

  private Response updateService(String name, String body) {
    ManagedService updated = ManagedService.fromJson(body);
    if (!updated.service().equals(name)) {
      throw new IllegalArgumentException("service name must match path: " + name);
    }
    Optional<ManagedService> existing = services.findByService(name);
    if (existing.isEmpty()) {
      return Response.text(404, "Not Found");
    }
    if (updated.equals(existing.get())) {
      return AdminResponses.json(200, updated.toJson());
    }
    services.update(updated);
    try {
      supervisor.restart(updated);
    } catch (RuntimeException error) {
      services.update(existing.get());
      return Response.text(502, error.getMessage());
    }
    return AdminResponses.json(200, updated.toJson());
  }

  private Response deleteService(String name) {
    if (!services.delete(name)) {
      return Response.text(404, "Not Found");
    }
    supervisor.stop(name);
    return new Response(204, Collections.emptyMap(), new byte[0]);
  }
}
