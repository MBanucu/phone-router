package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.UnauthorizedResponse;
import dev.mbanucu.phonerouter.core.handover.SubscriberKind;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Read-only Server-Sent Events stream at /_events/sse, opened with a short-lived ticket. */
public final class SseEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_events/sse";
  private static final long KEEP_ALIVE_MILLIS = 15_000L;

  private final ServiceAcl acl;
  private final SqliteEndpointDao endpoints;
  private final EventReplay eventReplay;
  private final EventHub hub;
  private final SseTicketStore tickets;
  private final EventTransportSelector transportSelector;

  public SseEndpoint(
      ServiceAcl acl,
      SqliteEndpointDao endpoints,
      EventReplay eventReplay,
      EventHub hub,
      SseTicketStore tickets) {
    this(acl, endpoints, eventReplay, hub, tickets, BuiltInEventTransports.registry());
  }

  public SseEndpoint(
      ServiceAcl acl,
      SqliteEndpointDao endpoints,
      EventReplay eventReplay,
      EventHub hub,
      SseTicketStore tickets,
      EventTransportRegistry transports) {
    this.acl = Objects.requireNonNull(acl, "acl");
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.eventReplay = Objects.requireNonNull(eventReplay, "eventReplay");
    this.hub = Objects.requireNonNull(hub, "hub");
    this.tickets = Objects.requireNonNull(tickets, "tickets");
    this.transportSelector =
        new EventTransportSelector(Objects.requireNonNull(transports, "transports"));
  }

  @Override
  public Response handle(Request request) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    SseSubscription subscription;
    try {
      subscription = SseSubscription.fromTarget(request.target());
    } catch (IllegalArgumentException e) {
      return Response.text(400, e.getMessage());
    }
    Optional<String> redeemed = tickets.redeem(subscription.ticket());
    if (redeemed.isEmpty()) {
      return UnauthorizedResponse.create();
    }
    String bearer = redeemed.get();
    if (!isAllowed(subscription.subscribe(), bearer)) {
      return Response.text(403, "Forbidden");
    }
    EventTransportSelection selection =
        transportSelector.select(
            subscription.subscribe().transports(),
            EventTransportRequest.standard(),
            Set.of(EventTransportKind.SSE));
    if (selection.chosen().isEmpty()) {
      return Response.text(400, selection.reason());
    }
    EventTransport transport = selection.chosen().get();
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/event-stream; charset=utf-8");
    headers.put("Cache-Control", "no-cache");
    headers.put("X-Accel-Buffering", "no");
    return Response.streaming(
        200, headers, out -> stream(out, subscription.subscribe(), bearer, transport));
  }

  private boolean isAllowed(SubscribeMessage subscribe, String bearerToken) {
    Set<String> allowed = acl.allowedServices(bearerToken);
    for (String service : subscribe.services()) {
      if (!allowed.contains(service)) {
        return false;
      }
    }
    return true;
  }

  private void stream(
      OutputStream out, SubscribeMessage subscribe, String bearerToken, EventTransport transport)
      throws IOException {
    SubscriberKind subscriberKind = transport.capabilities().subscriberKind();
    Object keepAliveMonitor = new Object();
    EventHub.Subscription subscription =
        hub.subscribeDeferred(
            Set.copyOf(subscribe.services()),
            subscriberKind,
            json -> sendLive(out, json),
            GadgetToken.hash(bearerToken),
            () -> {
              closeQuietly(out);
              synchronized (keepAliveMonitor) {
                keepAliveMonitor.notifyAll();
              }
            });
    try {
      ReplayResult replay = eventReplay.replay(subscribe.services(), subscribe.since());
      EventSnapshot snapshot =
          EventSnapshot.current(endpoints, subscribe.services(), replay.resyncServices());
      writeFrame(out, sseEvent("", EventSnapshot.TYPE, snapshot.toJson()));
      replayEvents(out, replay);
      subscription.activate(replayedSequences(replay));
      keepAlive(out, subscription, keepAliveMonitor);
    } finally {
      subscription.close();
    }
  }

  private static Set<Long> replayedSequences(ReplayResult replay) {
    Set<Long> sequences = new HashSet<>();
    for (EndpointEvent event : replay.events()) {
      sequences.add(event.seq());
    }
    return sequences;
  }

  private static void closeQuietly(OutputStream out) {
    try {
      out.close();
    } catch (IOException ignored) {
      // The peer may already have closed its side.
    }
  }

  private static void sendLive(OutputStream out, String json) throws IOException {
    JsonObject event = JsonObject.parse(json);
    writeFrame(
        out, sseEvent(Long.toString(event.requireLong("seq")), event.requireString("type"), json));
  }

  private static void replayEvents(OutputStream out, ReplayResult replay) throws IOException {
    for (EndpointEvent event : replay.events()) {
      writeFrame(out, sseEvent(Long.toString(event.seq()), event.type(), event.toJson()));
    }
  }

  private static String sseEvent(String id, String type, String data) {
    StringBuilder frame = new StringBuilder();
    if (!id.isEmpty()) {
      frame.append("id: ").append(id).append('\n');
    }
    frame.append("event: ").append(type).append('\n');
    frame.append("data: ").append(data).append("\n\n");
    return frame.toString();
  }

  private static void writeFrame(OutputStream out, String frame) throws IOException {
    synchronized (out) {
      out.write(frame.getBytes(StandardCharsets.UTF_8));
      out.flush();
    }
  }

  private static void keepAlive(
      OutputStream out, EventHub.Subscription subscription, Object monitor) throws IOException {
    while (!subscription.isClosed()) {
      synchronized (monitor) {
        if (subscription.isClosed()) {
          return;
        }
        try {
          monitor.wait(KEEP_ALIVE_MILLIS);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          return;
        }
      }
      if (subscription.isClosed()) {
        return;
      }
      writeFrame(out, ": keep-alive\n\n");
    }
  }
}
