package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.auth.BearerToken;
import dev.mbanucu.phonerouter.core.auth.UnauthorizedResponse;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.WebSocketConnection;
import dev.mbanucu.phonerouter.core.http.WebSocketFrame;
import dev.mbanucu.phonerouter.core.http.WebSocketHandshake;
import dev.mbanucu.phonerouter.core.http.WebSocketProtocolException;
import dev.mbanucu.phonerouter.core.json.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Agent control socket at /_agent: authenticates gadgets and dispatches protocol messages. */
public final class AgentEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_agent";
  private static final int NORMAL_CLOSURE = 1000;
  private static final int PROTOCOL_ERROR = 1002;
  private static final int UNSUPPORTED_DATA = 1003;
  private static final int POLICY_VIOLATION = 1008;
  private static final String BAD_REQUEST = "bad_request";

  private final AgentService service;
  private final GadgetLookup gadgets;

  public AgentEndpoint(AgentService service, GadgetLookup gadgets) {
    this.service = Objects.requireNonNull(service, "service");
    this.gadgets = Objects.requireNonNull(gadgets, "gadgets");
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
    Optional<String> resolved = gadgets.gadgetFor(token);
    if (resolved.isEmpty()) {
      connection.sendClose(POLICY_VIOLATION, "unknown gadget");
      return;
    }
    String gadget = resolved.get();
    service.recordActivity(gadget);
    AgentCommandChannel.Connection link =
        service
            .commands()
            .connect(gadget, payload -> connection.send(textFrame(payload)), connection::close);
    OnDemandLeaseBroker.Connection leaseLink =
        service.leases().connect(gadget, payload -> connection.send(textFrame(payload)));
    AgentSession session = new AgentSession(gadget, service);
    try {
      messageLoop(connection, session);
    } catch (WebSocketProtocolException e) {
      connection.sendClose(e.statusCode(), e.getMessage());
    } finally {
      link.close();
      leaseLink.close();
    }
  }

  private void messageLoop(WebSocketConnection connection, AgentSession session)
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
          return;
        case TEXT:
        case BINARY:
          if (messageOpcode != null) {
            throw new WebSocketProtocolException(1002, "new message before continuation finished");
          }
          pending.reset();
          appendFragment(pending, frame.payload());
          messageOpcode = frame.opcode();
          if (frame.fin()) {
            if (!handleMessage(connection, session, messageOpcode, pending)) {
              return;
            }
            messageOpcode = null;
          }
          break;
        case CONTINUATION:
          if (messageOpcode == null) {
            throw new WebSocketProtocolException(1002, "unexpected continuation frame");
          }
          appendFragment(pending, frame.payload());
          if (frame.fin()) {
            if (!handleMessage(connection, session, messageOpcode, pending)) {
              return;
            }
            messageOpcode = null;
          }
          break;
      }
    }
  }

  private boolean handleMessage(
      WebSocketConnection connection,
      AgentSession session,
      WebSocketFrame.Opcode opcode,
      ByteArrayOutputStream pending)
      throws IOException {
    if (opcode != WebSocketFrame.Opcode.TEXT) {
      refuse(connection, "message must be text", UNSUPPORTED_DATA);
      return false;
    }
    String text = pending.toString(StandardCharsets.UTF_8);
    try {
      Optional<String> reply = session.handle(text);
      if (reply.isPresent()) {
        connection.send(textFrame(reply.get()));
      }
      return true;
    } catch (IllegalArgumentException error) {
      refuse(connection, error.getMessage(), PROTOCOL_ERROR);
      return false;
    }
  }

  private static void refuse(WebSocketConnection connection, String reason, int closeStatus)
      throws IOException {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("type", "error");
    fields.put("code", BAD_REQUEST);
    fields.put("reason", reason);
    connection.send(textFrame(Json.stringify(fields)));
    connection.sendClose(closeStatus, BAD_REQUEST);
  }

  private static void appendFragment(ByteArrayOutputStream pending, byte[] payload)
      throws WebSocketProtocolException {
    if (pending.size() + payload.length > WebSocketConnection.MAX_PAYLOAD_BYTES) {
      throw new WebSocketProtocolException(1009, "payload too large");
    }
    pending.writeBytes(payload);
  }

  private static WebSocketFrame textFrame(String text) {
    return new WebSocketFrame(
        WebSocketFrame.Opcode.TEXT, true, text.getBytes(StandardCharsets.UTF_8));
  }
}
