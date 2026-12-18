package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.auth.BearerToken;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.UnauthorizedResponse;
import dev.mbanucu.phonerouter.core.handover.EndpointAck;
import dev.mbanucu.phonerouter.core.handover.HandoverCoordinator;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.WebSocketConnection;
import dev.mbanucu.phonerouter.core.http.WebSocketFrame;
import dev.mbanucu.phonerouter.core.http.WebSocketHandshake;
import dev.mbanucu.phonerouter.core.http.WebSocketProtocolException;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** WebSocket event socket at /_events: subscribe with a per-service ACL. */
public final class EventsEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_events";
  private static final int NORMAL_CLOSURE = 1000;
  private static final int PROTOCOL_ERROR = 1002;
  private static final int UNSUPPORTED_DATA = 1003;
  private static final int POLICY_VIOLATION = 1008;
  private static final String BAD_REQUEST = "bad_request";
  private static final String FORBIDDEN = "forbidden";

  private final ServiceAcl acl;
  private final SqliteEndpointDao endpoints;
  private final EventReplay eventReplay;
  private final EventHub hub;
  private final HandoverCoordinator handovers;
  private final EventTransportSelector transportSelector;

  public EventsEndpoint(
      ServiceAcl acl,
      SqliteEndpointDao endpoints,
      EventReplay eventReplay,
      EventHub hub,
      HandoverCoordinator handovers) {
    this(acl, endpoints, eventReplay, hub, handovers, BuiltInEventTransports.registry());
  }

  public EventsEndpoint(
      ServiceAcl acl,
      SqliteEndpointDao endpoints,
      EventReplay eventReplay,
      EventHub hub,
      HandoverCoordinator handovers,
      EventTransportRegistry transports) {
    this.acl = Objects.requireNonNull(acl, "acl");
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.eventReplay = Objects.requireNonNull(eventReplay, "eventReplay");
    this.hub = Objects.requireNonNull(hub, "hub");
    this.handovers = Objects.requireNonNull(handovers, "handovers");
    this.transportSelector =
        new EventTransportSelector(Objects.requireNonNull(transports, "transports"));
  }

  @Override
  public Response handle(Request request) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    Optional<String> token = BearerToken.from(request);
    if (token.isEmpty()) {
      return UnauthorizedResponse.create();
    }
    return WebSocketHandshake.accept(request, connection -> serve(connection, token.get()));
  }

  private void serve(WebSocketConnection connection, String token) throws IOException {
    EventHub.Subscription subscription = null;
    try {
      Optional<SubscribeMessage> subscribe = readSubscribe(connection);
      if (subscribe.isEmpty()) {
        return;
      }
      if (!isAllowed(connection, subscribe.get(), token)) {
        return;
      }
      SubscribeMessage allowed = subscribe.get();
      Optional<EventTransport> selected = selectTransport(connection, allowed);
      if (selected.isEmpty()) {
        return;
      }
      subscription =
          hub.subscribeDeferred(
              Set.copyOf(allowed.services()),
              selected.get().capabilities().subscriberKind(),
              payload -> connection.send(textFrame(payload)),
              GadgetToken.hash(token),
              connection::close);
      ReplayResult replay = eventReplay.replay(allowed.services(), allowed.since());
      connection.send(textFrame(subscribedJson(allowed)));
      connection.send(
          textFrame(
              EventSnapshot.current(endpoints, allowed.services(), replay.resyncServices())
                  .toJson()));
      replayEvents(connection, replay);
      subscription.activate(replayedSequences(replay));
      awaitMessages(connection, subscription);
    } catch (WebSocketProtocolException e) {
      connection.sendClose(e.statusCode(), e.getMessage());
    } finally {
      if (subscription != null) {
        subscription.close();
      }
    }
  }

  private Optional<EventTransport> selectTransport(
      WebSocketConnection connection, SubscribeMessage subscribe) throws IOException {
    EventTransportSelection selection =
        transportSelector.select(
            subscribe.transports(),
            EventTransportRequest.standard(),
            Set.of(EventTransportKind.WSS));
    if (selection.chosen().isEmpty()) {
      refuse(connection, BAD_REQUEST, Optional.empty(), selection.reason(), PROTOCOL_ERROR);
      return Optional.empty();
    }
    return selection.chosen();
  }

  private static Set<Long> replayedSequences(ReplayResult replay) {
    Set<Long> sequences = new HashSet<>();
    for (EndpointEvent event : replay.events()) {
      sequences.add(event.seq());
    }
    return sequences;
  }

  private static Optional<SubscribeMessage> readSubscribe(WebSocketConnection connection)
      throws IOException {
    ByteArrayOutputStream pending = new ByteArrayOutputStream();
    WebSocketFrame.Opcode messageOpcode = null;
    while (true) {
      WebSocketFrame frame = connection.readFrame();
      switch (frame.opcode()) {
        case PING:
          connection.send(WebSocketFrame.pong(frame.payload()));
          break;
        case PONG:
          break;
        case CLOSE:
          connection.sendClose(NORMAL_CLOSURE, "");
          return Optional.empty();
        case BINARY:
          refuse(
              connection,
              BAD_REQUEST,
              Optional.empty(),
              "subscribe must be text",
              UNSUPPORTED_DATA);
          return Optional.empty();
        case TEXT:
        case CONTINUATION:
          if (frame.opcode() == WebSocketFrame.Opcode.TEXT && messageOpcode != null) {
            throw new WebSocketProtocolException(1002, "new message before continuation finished");
          }
          if (frame.opcode() == WebSocketFrame.Opcode.CONTINUATION && messageOpcode == null) {
            throw new WebSocketProtocolException(1002, "unexpected continuation frame");
          }
          if (messageOpcode == null) {
            pending.reset();
            messageOpcode = WebSocketFrame.Opcode.TEXT;
          }
          appendFragment(pending, frame.payload());
          if (frame.fin()) {
            return parseSubscribe(connection, pending);
          }
          break;
      }
    }
  }

  private static void appendFragment(ByteArrayOutputStream pending, byte[] payload)
      throws WebSocketProtocolException {
    if (pending.size() + payload.length > WebSocketConnection.MAX_PAYLOAD_BYTES) {
      throw new WebSocketProtocolException(1009, "payload too large");
    }
    pending.writeBytes(payload);
  }

  private static Optional<SubscribeMessage> parseSubscribe(
      WebSocketConnection connection, ByteArrayOutputStream pending) throws IOException {
    try {
      return Optional.of(SubscribeMessage.fromJson(pending.toString(StandardCharsets.UTF_8)));
    } catch (IllegalArgumentException e) {
      refuse(connection, BAD_REQUEST, Optional.empty(), e.getMessage(), PROTOCOL_ERROR);
      return Optional.empty();
    }
  }

  private boolean isAllowed(
      WebSocketConnection connection, SubscribeMessage subscribe, String token) throws IOException {
    Set<String> allowed = acl.allowedServices(token);
    for (String service : subscribe.services()) {
      if (!allowed.contains(service)) {
        refuse(
            connection,
            FORBIDDEN,
            Optional.of(service),
            "service not allowed: " + service,
            POLICY_VIOLATION);
        return false;
      }
    }
    return true;
  }

  private static void refuse(
      WebSocketConnection connection,
      String code,
      Optional<String> service,
      String reason,
      int closeStatus)
      throws IOException {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", "error");
    fields.put("code", code);
    service.ifPresent(value -> fields.put("service", value));
    fields.put("reason", reason);
    connection.send(textFrame(Json.stringify(fields)));
    connection.sendClose(closeStatus, code);
  }

  private static String subscribedJson(SubscribeMessage subscribe) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", "subscribed");
    fields.put("services", subscribe.services());
    return Json.stringify(fields);
  }

  private static void replayEvents(WebSocketConnection connection, ReplayResult replay)
      throws IOException {
    for (EndpointEvent event : replay.events()) {
      connection.send(textFrame(event.toJson()));
    }
  }

  private void awaitMessages(WebSocketConnection connection, EventHub.Subscription subscription)
      throws IOException {
    while (true) {
      WebSocketFrame frame = connection.readFrame();
      switch (frame.opcode()) {
        case PING:
          connection.send(WebSocketFrame.pong(frame.payload()));
          break;
        case PONG:
          break;
        case CLOSE:
          connection.sendClose(NORMAL_CLOSURE, "");
          return;
        case TEXT:
          acknowledge(subscription.id(), frame);
          break;
        default:
          throw new WebSocketProtocolException(1002, "unexpected frame after subscribe");
      }
    }
  }

  private void acknowledge(String subscriberId, WebSocketFrame frame) throws IOException {
    if (!frame.fin()) {
      throw new WebSocketProtocolException(1002, "fragmented message after subscribe");
    }
    Optional<EndpointAck> ack;
    try {
      ack = EndpointAck.parseIfPresent(new String(frame.payload(), StandardCharsets.UTF_8));
    } catch (IllegalArgumentException e) {
      throw new WebSocketProtocolException(1002, e.getMessage());
    }
    if (ack.isEmpty()) {
      throw new WebSocketProtocolException(1002, "unexpected message after subscribe");
    }
    handovers.acknowledge(subscriberId, ack.get(), System.currentTimeMillis());
  }

  private static WebSocketFrame textFrame(String text) {
    return new WebSocketFrame(
        WebSocketFrame.Opcode.TEXT, true, text.getBytes(StandardCharsets.UTF_8));
  }
}
