package dev.mbanucu.phonerouter.core.http;

import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import java.net.InetAddress;
import java.net.Socket;

/** JVM test: an idle WebSocket gets a server ping and closes when no pong arrives. */
public final class WebSocketIdleTimeoutTest {
  public static void main(String[] args) throws Exception {
    idleWebSocketIsPingedThenClosed();
    System.out.println("PASS WebSocketIdleTimeoutTest");
  }

  private static void idleWebSocketIsPingedThenClosed() throws Exception {
    HttpServer.Handler handler =
        request ->
            WebSocketHandshake.accept(
                request,
                connection -> {
                  while (true) {
                    WebSocketFrame frame = connection.readFrame();
                    if (frame.opcode() == WebSocketFrame.Opcode.CLOSE) {
                      return;
                    }
                  }
                });
    try (HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(),
            0,
            handler,
            5_000L,
            300L,
            HttpServer.MAX_CONNECTIONS_PER_IDENTITY)) {
      server.start();
      try (Socket socket = TestWebSocketClient.connect(server)) {
        TestWebSocketClient.send(
            socket,
            TestWebSocketClient.upgradeRequest("/ws", null)
                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
        String head = TestWebSocketClient.readHead(socket.getInputStream());
        assertTrue(head.startsWith("HTTP/1.1 101 "), "upgrade status: " + head);

        Frame ping = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(WebSocketFrame.Opcode.PING.code(), ping.opcode());
        Frame close = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals(TestWebSocketClient.OPCODE_CLOSE, close.opcode());
        assertEquals(1001, TestWebSocketClient.closeStatus(close));
      }
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
