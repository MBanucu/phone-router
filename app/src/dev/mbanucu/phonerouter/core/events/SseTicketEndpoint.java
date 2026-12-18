package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.auth.BearerToken;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Issues a short-lived SSE ticket for an authenticated bearer token. */
public final class SseTicketEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_events/ticket";

  private final SseTicketStore tickets;

  public SseTicketEndpoint(SseTicketStore tickets) {
    this.tickets = Objects.requireNonNull(tickets, "tickets");
  }

  @Override
  public Response handle(Request request) {
    if (!"POST".equals(request.method())) {
      return Response.methodNotAllowed("POST");
    }
    String bearer = BearerToken.from(request).orElse("");
    if (bearer.isEmpty()) {
      return unauthorized();
    }
    SseTicketStore.IssuedTicket issued = tickets.issue(bearer);
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("ticket", issued.ticket());
    fields.put("expiresAt", issued.expiresAt());
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "application/json; charset=utf-8");
    headers.put("Cache-Control", "no-store");
    return new Response(200, headers, Json.stringify(fields).getBytes(StandardCharsets.UTF_8));
  }

  private static Response unauthorized() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("WWW-Authenticate", "Bearer");
    return new Response(401, headers, "Unauthorized".getBytes(StandardCharsets.UTF_8));
  }
}
