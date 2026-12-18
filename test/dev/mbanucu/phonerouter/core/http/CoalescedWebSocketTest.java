package dev.mbanucu.phonerouter.core.http;

import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** JVM test: bytes buffered with the HTTP upgrade request are passed to the WebSocket reader. */
public final class CoalescedWebSocketTest {
  public static void main(String[] args) throws Exception {
    coalescedFirstWebSocketFrameIsRead();
    System.out.println("PASS CoalescedWebSocketTest");
  }

  private static void coalescedFirstWebSocketFrameIsRead() throws Exception {
    HttpServer.Handler handler =
        request ->
            WebSocketHandshake.accept(
                request,
                connection -> {
                  WebSocketFrame frame = connection.readFrame();
                  connection.send(
                      new WebSocketFrame(WebSocketFrame.Opcode.TEXT, true, frame.payload()));
                });
    try (HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      server.start();
      try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
        socket.setSoTimeout(2000);
        ByteArrayOutputStream coalesced = new ByteArrayOutputStream();
        coalesced.writeBytes(
            TestWebSocketClient.upgradeRequest("/ws", null).getBytes(StandardCharsets.ISO_8859_1));
        coalesced.writeBytes(maskedText("hello"));
        socket.getOutputStream().write(coalesced.toByteArray());
        socket.getOutputStream().flush();

        String head = TestWebSocketClient.readHead(socket.getInputStream());
        assertTrue(head.startsWith("HTTP/1.1 101 "), "upgrade status: " + head);
        Frame echoed = TestWebSocketClient.readFrame(socket.getInputStream());
        assertEquals("hello", new String(echoed.payload(), StandardCharsets.UTF_8));
      }
    }
  }

  private static byte[] maskedText(String text) {
    byte[] payload = text.getBytes(StandardCharsets.UTF_8);
    byte[] mask = {0x12, 0x34, 0x56, 0x78};
    ByteArrayOutputStream frame = new ByteArrayOutputStream();
    frame.write(0x81);
    frame.write(0x80 | payload.length);
    frame.writeBytes(mask);
    for (int i = 0; i < payload.length; i++) {
      frame.write(payload[i] ^ mask[i % mask.length]);
    }
    return frame.toByteArray();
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
