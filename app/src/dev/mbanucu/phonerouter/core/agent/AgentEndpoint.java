package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.WebSocketConnection;
import dev.mbanucu.phonerouter.core.http.WebSocketFrame;
import dev.mbanucu.phonerouter.core.http.WebSocketHandshake;
import dev.mbanucu.phonerouter.core.http.WebSocketProtocolException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Agent control socket at /_agent: upgrades to WebSocket and echoes messages and ping/pong. */
public final class AgentEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_agent";
  private static final int NORMAL_CLOSURE = 1000;

  @Override
  public Response handle(Request request) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    return WebSocketHandshake.accept(request, this::serve);
  }

  private void serve(WebSocketConnection connection) throws IOException {
    try {
      echoLoop(connection);
    } catch (WebSocketProtocolException e) {
      connection.sendClose(e.statusCode(), e.getMessage());
    }
  }

  private void echoLoop(WebSocketConnection connection) throws IOException {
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
            echo(connection, messageOpcode, pending);
            messageOpcode = null;
          }
          break;
        case CONTINUATION:
          if (messageOpcode == null) {
            throw new WebSocketProtocolException(1002, "unexpected continuation frame");
          }
          appendFragment(pending, frame.payload());
          if (frame.fin()) {
            echo(connection, messageOpcode, pending);
            messageOpcode = null;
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

  private static void echo(
      WebSocketConnection connection, WebSocketFrame.Opcode opcode, ByteArrayOutputStream pending)
      throws IOException {
    connection.send(new WebSocketFrame(opcode, true, pending.toByteArray()));
  }
}
