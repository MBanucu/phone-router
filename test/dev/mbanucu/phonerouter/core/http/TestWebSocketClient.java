package dev.mbanucu.phonerouter.core.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;

/** Minimal WebSocket client for JVM tests that drive the real HttpServer. */
public final class TestWebSocketClient {
  public static final int OPCODE_TEXT = 0x1;
  public static final int OPCODE_CLOSE = 0x8;
  private static final String RFC_KEY = "dGhlIHNhbXBsZSBub25jZQ==";

  private TestWebSocketClient() {}

  public static Socket connect(HttpServer server) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
    socket.setSoTimeout(3000);
    return socket;
  }

  public static Socket upgradedSocket(HttpServer server, String path, String token)
      throws IOException {
    Socket socket = connect(server);
    send(socket, upgradeRequest(path, token).getBytes(StandardCharsets.ISO_8859_1));
    String head = readHead(socket.getInputStream());
    if (!head.startsWith("HTTP/1.1 101 Switching Protocols\r\n")) {
      throw new AssertionError("101 status: " + head);
    }
    return socket;
  }

  public static String upgradeRequest(String path, String token) {
    StringBuilder request = new StringBuilder();
    request.append("GET ").append(path).append(" HTTP/1.1\r\n");
    request.append("Host: localhost\r\n");
    request.append("Upgrade: websocket\r\n");
    request.append("Connection: Upgrade\r\n");
    request.append("Sec-WebSocket-Key: ").append(RFC_KEY).append("\r\n");
    request.append("Sec-WebSocket-Version: 13\r\n");
    if (token != null) {
      request.append("Authorization: Bearer ").append(token).append("\r\n");
    }
    request.append("\r\n");
    return request.toString();
  }

  public static void sendText(Socket socket, String text) throws IOException {
    send(socket, maskedFrame(OPCODE_TEXT, text.getBytes(StandardCharsets.UTF_8)));
  }

  public static void sendClose(Socket socket) throws IOException {
    send(socket, maskedFrame(OPCODE_CLOSE, new byte[] {0x03, (byte) 0xE8}));
  }

  public static void send(Socket socket, byte[] bytes) throws IOException {
    OutputStream out = socket.getOutputStream();
    out.write(bytes);
    out.flush();
  }

  public static String readHead(InputStream in) throws IOException {
    byte[] terminator = {'\r', '\n', '\r', '\n'};
    ByteArrayOutputStream head = new ByteArrayOutputStream();
    int matched = 0;
    while (matched < terminator.length) {
      int b = in.read();
      if (b == -1) {
        throw new AssertionError(
            "connection closed before header end: " + head.toString(StandardCharsets.ISO_8859_1));
      }
      head.write(b);
      if (b == terminator[matched]) {
        matched++;
      } else {
        matched = b == terminator[0] ? 1 : 0;
      }
    }
    return head.toString(StandardCharsets.ISO_8859_1);
  }

  public static Map<String, String> headers(String head) {
    Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    String[] lines = head.split("\r\n");
    for (int i = 1; i < lines.length; i++) {
      if (lines[i].isEmpty()) {
        continue;
      }
      int colon = lines[i].indexOf(':');
      if (colon < 0) {
        throw new AssertionError("bad header line: " + lines[i]);
      }
      headers.put(lines[i].substring(0, colon).trim(), lines[i].substring(colon + 1).trim());
    }
    return headers;
  }

  public static Frame readFrame(InputStream in) throws IOException {
    int first = in.read();
    int second = in.read();
    if (first == -1 || second == -1) {
      throw new AssertionError("connection closed before a frame arrived");
    }
    int opcode = first & 0x0F;
    long length = second & 0x7F;
    if (length == 126) {
      length = ((long) in.read() << 8) | in.read();
    } else if (length == 127) {
      length = 0;
      for (int i = 0; i < 8; i++) {
        length = (length << 8) | in.read();
      }
    }
    if ((second & 0x80) != 0) {
      throw new AssertionError("server frame must not be masked");
    }
    byte[] payload = new byte[(int) length];
    int read = 0;
    while (read < payload.length) {
      int n = in.read(payload, read, payload.length - read);
      if (n == -1) {
        throw new AssertionError("connection closed inside a frame");
      }
      read += n;
    }
    return new Frame(opcode, payload);
  }

  public static int closeStatus(Frame close) {
    byte[] payload = close.payload();
    if (payload.length < 2) {
      throw new AssertionError("close frame without status code");
    }
    return ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
  }

  private static byte[] maskedFrame(int opcode, byte[] payload) {
    byte[] mask = {0x12, 0x34, 0x56, 0x78};
    ByteArrayOutputStream frame = new ByteArrayOutputStream();
    frame.write(0x80 | opcode);
    if (payload.length <= 125) {
      frame.write(0x80 | payload.length);
    } else {
      frame.write(0x80 | 126);
      frame.write((payload.length >>> 8) & 0xFF);
      frame.write(payload.length & 0xFF);
    }
    frame.writeBytes(mask);
    for (int i = 0; i < payload.length; i++) {
      frame.write(payload[i] ^ mask[i % mask.length]);
    }
    return frame.toByteArray();
  }

  public record Frame(int opcode, byte[] payload) {}
}
