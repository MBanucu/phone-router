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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Agent control socket at /_agent: upgrades to WebSocket, receives command ACKs, and echoes other
 * messages and ping/pong.
 */
public final class AgentEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_agent";
  private static final int NORMAL_CLOSURE = 1000;
  private static final int POLICY_VIOLATION = 1008;

  private final AgentCommandChannel commands;
  private final GadgetLookup gadgets;
  private final LongSupplier clock;

  public AgentEndpoint(AgentCommandChannel commands, GadgetLookup gadgets) {
    this(commands, gadgets, System::currentTimeMillis);
  }

  public AgentEndpoint(AgentCommandChannel commands, GadgetLookup gadgets, LongSupplier clock) {
    this.commands = Objects.requireNonNull(commands, "commands");
    this.gadgets = Objects.requireNonNull(gadgets, "gadgets");
    this.clock = Objects.requireNonNull(clock, "clock");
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
    AgentCommandChannel.Connection link =
        commands.connect(gadget, payload -> connection.send(textFrame(payload)));
    try {
      echoLoop(connection, gadget);
    } catch (WebSocketProtocolException e) {
      connection.sendClose(e.statusCode(), e.getMessage());
    } finally {
      link.close();
    }
  }

  private void echoLoop(WebSocketConnection connection, String gadget) throws IOException {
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
            handleMessage(connection, gadget, messageOpcode, pending);
            messageOpcode = null;
          }
          break;
        case CONTINUATION:
          if (messageOpcode == null) {
            throw new WebSocketProtocolException(1002, "unexpected continuation frame");
          }
          appendFragment(pending, frame.payload());
          if (frame.fin()) {
            handleMessage(connection, gadget, messageOpcode, pending);
            messageOpcode = null;
          }
          break;
      }
    }
  }

  private void handleMessage(
      WebSocketConnection connection,
      String gadget,
      WebSocketFrame.Opcode opcode,
      ByteArrayOutputStream pending)
      throws IOException {
    if (opcode == WebSocketFrame.Opcode.TEXT && acknowledge(gadget, pending)) {
      return;
    }
    connection.send(new WebSocketFrame(opcode, true, pending.toByteArray()));
  }

  private boolean acknowledge(String gadget, ByteArrayOutputStream pending)
      throws WebSocketProtocolException {
    String text = pending.toString(StandardCharsets.UTF_8);
    Optional<CommandAck> ack;
    try {
      ack = CommandAck.parseIfPresent(text);
    } catch (IllegalArgumentException e) {
      throw new WebSocketProtocolException(1002, e.getMessage());
    }
    ack.ifPresent(value -> commands.acknowledge(gadget, value, clock.getAsLong()));
    return ack.isPresent();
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
