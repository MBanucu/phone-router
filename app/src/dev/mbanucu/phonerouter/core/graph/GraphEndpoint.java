package dev.mbanucu.phonerouter.core.graph;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.util.function.Supplier;

/** Read-only admin API for the directory network graph under /_admin/graph. */
public final class GraphEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_admin/graph";
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  private final Supplier<NetworkGraph> source;

  public GraphEndpoint(Supplier<NetworkGraph> source) {
    if (source == null) {
      throw new IllegalArgumentException("source must not be null");
    }
    this.source = source;
  }

  @Override
  public Response handle(Request request) {
    if (!PATH.equals(request.path())) {
      return Response.text(404, "Not Found");
    }
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    NetworkGraph graph = GraphValidation.require(source.get(), "graph");
    return Response.text(200, JSON_TYPE, graph.toJson());
  }
}
