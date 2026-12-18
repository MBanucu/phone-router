package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;

/** Routes directory requests; unknown paths return 404 until routes land. */
public final class RouterHandler implements HttpServer.Handler {
  @Override
  public Response handle(Request request) {
    return Response.text(404, "Not Found");
  }
}
