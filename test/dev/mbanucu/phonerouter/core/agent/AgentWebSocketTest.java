package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/** JVM tests for the WSS /_agent upgrade, token auth, and echo ping/pong. */
public final class AgentWebSocketTest {
  private static final String RFC_KEY = "dGhlIHNhbXBsZSBub25jZQ==";
  private static final String RFC_ACCEPT = "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=";
  private static final int OPCODE_TEXT = 0x1;
  private static final int OPCODE_CLOSE = 0x8;
  private static final int OPCODE_PING = 0x9;
  private static final int OPCODE_PONG = 0xA;

  public static void main(String[] args) throws Exception {
    upgradeWithoutTokenIsRejected();
    upgradeWithValidTokenSwitchesProtocols();
    unknownTextMessageGetsErrorFrame();
    pingFrameGetsPongWithSamePayload();
    closeFrameEndsConnection();
    nonUpgradeGetReturnsUpgradeRequired();
    unsupportedVersionReturnsUpgradeRequired();
    missingKeyReturnsBadRequest();
    nonGetMethodIsNotAllowed();
    unknownGadgetClosesWithPolicyViolation();
    System.out.println("PASS AgentWebSocketTest");
  }

  private static void upgradeWithoutTokenIsRejected() throws Exception {
    Fixture fixture = new Fixture();
    try (HttpServer server = fixture.server();
        Socket socket = connect(server)) {
      send(socket, upgradeRequest(null, "13", RFC_KEY));
      String head = readHead(socket.getInputStream());

      assertTrue(head.startsWith("HTTP/1.1 401 Unauthorized\r\n"), "401 status: " + head);
      assertEquals("Bearer", headers(head).get("WWW-Authenticate"));
    }
  }

  private static void upgradeWithValidTokenSwitchesProtocols() throws Exception {
    Fixture fixture = new Fixture();
    try (HttpServer server = fixture.server();
        Socket socket = connect(server)) {
      send(socket, upgradeRequest(fixture.rawToken(), "13", RFC_KEY));
      String head = readHead(socket.getInputStream());

      assertTrue(head.startsWith("HTTP/1.1 101 Switching Protocols\r\n"), "101 status: " + head);
      Map<String, String> responseHeaders = headers(head);
      assertEquals("websocket", responseHeaders.get("Upgrade"));
      assertEquals("Upgrade", responseHeaders.get("Connection"));
      assertEquals(RFC_ACCEPT, responseHeaders.get("Sec-WebSocket-Accept"));
    }
  }

  private static void unknownTextMessageGetsErrorFrame() throws Exception {
    Fixture fixture = new Fixture();
    try (HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.rawToken());
      try {
        send(
            socket,
            maskedFrame(OPCODE_TEXT, "{\"type\":\"mystery\"}".getBytes(StandardCharsets.UTF_8)));
        Frame reply = readFrame(socket.getInputStream());

        assertEquals(OPCODE_TEXT, reply.opcode());
        String body = new String(reply.payload(), StandardCharsets.UTF_8);
        assertTrue(body.contains("\"type\":\"error\""), "error frame: " + body);
        assertTrue(body.contains("unknown message type"), "error reason: " + body);
      } finally {
        socket.close();
      }
    }
  }

  private static void pingFrameGetsPongWithSamePayload() throws Exception {
    Fixture fixture = new Fixture();
    try (HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.rawToken());
      try {
        byte[] payload = {1, 2, 3, 4};
        send(socket, maskedFrame(OPCODE_PING, payload));
        Frame reply = readFrame(socket.getInputStream());

        assertEquals(OPCODE_PONG, reply.opcode());
        assertArrayEquals(payload, reply.payload());
      } finally {
        socket.close();
      }
    }
  }

  private static void closeFrameEndsConnection() throws Exception {
    Fixture fixture = new Fixture();
    try (HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.rawToken());
      try {
        send(socket, maskedFrame(OPCODE_CLOSE, new byte[] {0x03, (byte) 0xE8}));
        Frame reply = readFrame(socket.getInputStream());

        assertEquals(OPCODE_CLOSE, reply.opcode());
        assertEquals(-1, socket.getInputStream().read());
      } finally {
        socket.close();
      }
    }
  }

  private static void nonUpgradeGetReturnsUpgradeRequired() throws Exception {
    Fixture fixture = new Fixture();
    Request request =
        new Request(
            "GET", "/_agent", Map.of("Authorization", "Bearer " + fixture.rawToken()), new byte[0]);

    Response response = fixture.handle(request);

    assertEquals(426, response.status());
    assertEquals("websocket", response.headers().get("Upgrade"));
  }

  private static void unsupportedVersionReturnsUpgradeRequired() throws Exception {
    Fixture fixture = new Fixture();
    Request request = upgradeRequest(fixture.rawToken(), "8", RFC_KEY, "/_agent");

    Response response = fixture.handle(request);

    assertEquals(426, response.status());
    assertEquals("13", response.headers().get("Sec-WebSocket-Version"));
  }

  private static void missingKeyReturnsBadRequest() throws Exception {
    Fixture fixture = new Fixture();
    Request request = upgradeRequest(fixture.rawToken(), "13", null, "/_agent");

    Response response = fixture.handle(request);

    assertEquals(400, response.status());
  }

  private static void nonGetMethodIsNotAllowed() throws Exception {
    Fixture fixture = new Fixture();
    Request request =
        new Request(
            "POST",
            "/_agent",
            Map.of(
                "Authorization",
                "Bearer " + fixture.rawToken(),
                "Upgrade",
                "websocket",
                "Connection",
                "Upgrade",
                "Sec-WebSocket-Key",
                RFC_KEY,
                "Sec-WebSocket-Version",
                "13"),
            new byte[0]);

    Response response = fixture.handle(request);

    assertEquals(405, response.status());
    assertEquals("GET", response.headers().get("Allow"));
  }

  private static void unknownGadgetClosesWithPolicyViolation() throws Exception {
    Fixture fixture = new Fixture();
    try (HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, GadgetToken.generate().token());
      try {
        Frame close = readFrame(socket.getInputStream());

        assertEquals(OPCODE_CLOSE, close.opcode());
        assertEquals(1008, ((close.payload()[0] & 0xFF) << 8) | (close.payload()[1] & 0xFF));
        assertEquals(-1, socket.getInputStream().read());
      } finally {
        socket.close();
      }
    }
  }

  private static Request upgradeRequest(String token, String version, String key, String path) {
    Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    headers.put("Upgrade", "websocket");
    headers.put("Connection", "Upgrade");
    headers.put("Sec-WebSocket-Version", version);
    if (key != null) {
      headers.put("Sec-WebSocket-Key", key);
    }
    if (token != null) {
      headers.put("Authorization", "Bearer " + token);
    }
    return new Request("GET", path, headers, new byte[0]);
  }

  private static String upgradeRequest(String token, String version, String key) {
    StringBuilder request = new StringBuilder();
    request.append("GET /_agent HTTP/1.1\r\n");
    request.append("Host: localhost\r\n");
    request.append("Upgrade: websocket\r\n");
    request.append("Connection: Upgrade\r\n");
    if (key != null) {
      request.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
    }
    request.append("Sec-WebSocket-Version: ").append(version).append("\r\n");
    if (token != null) {
      request.append("Authorization: Bearer ").append(token).append("\r\n");
    }
    request.append("\r\n");
    return request.toString();
  }

  private static Socket connect(HttpServer server) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
    socket.setSoTimeout(3000);
    return socket;
  }

  private static Socket upgradedSocket(HttpServer server, String token) throws IOException {
    Socket socket = connect(server);
    send(socket, upgradeRequest(token, "13", RFC_KEY));
    String head = readHead(socket.getInputStream());
    assertTrue(head.startsWith("HTTP/1.1 101 Switching Protocols\r\n"), "101 status: " + head);
    return socket;
  }

  private static void send(Socket socket, String request) throws IOException {
    send(socket, request.getBytes(StandardCharsets.ISO_8859_1));
  }

  private static void send(Socket socket, byte[] bytes) throws IOException {
    OutputStream out = socket.getOutputStream();
    out.write(bytes);
    out.flush();
  }

  private static String readHead(InputStream in) throws IOException {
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

  private static Map<String, String> headers(String head) {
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

  private static byte[] maskedFrame(int opcode, byte[] payload) {
    byte[] mask = {0x12, 0x34, 0x56, 0x78};
    ByteArrayOutputStream frame = new ByteArrayOutputStream();
    frame.write(0x80 | opcode);
    if (payload.length > 125) {
      throw new IllegalArgumentException("test frames stay below 126 bytes");
    }
    frame.write(0x80 | payload.length);
    frame.writeBytes(mask);
    for (int i = 0; i < payload.length; i++) {
      frame.write(payload[i] ^ mask[i % mask.length]);
    }
    return frame.toByteArray();
  }

  private record Frame(int opcode, byte[] payload) {}

  private static Frame readFrame(InputStream in) throws IOException {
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

  private static final class Fixture {
    private final GadgetToken gadgetToken = GadgetToken.generate();
    private final HttpServer.Handler handler;

    Fixture() {
      TokenVerifier verifier = candidate -> GadgetToken.verify(candidate, gadgetToken.tokenHash());
      RouterHandler router =
          new RouterHandler(
              singleGadgetDatabase(gadgetToken.tokenHash()),
              new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime),
              verifier);
      this.handler = new TokenAuth(router, verifier);
    }

    String rawToken() {
      return gadgetToken.token();
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
      server.start();
      return server;
    }

    Response handle(Request request) throws Exception {
      return handler.handle(request);
    }

    private static SqlDatabase singleGadgetDatabase(String tokenHash) {
      return new SqlDatabase() {
        @Override
        public int execute(String sql, List<String> arguments) {
          throw new AssertionError("unexpected SQL");
        }

        @Override
        public List<SqlRow> query(String sql, List<String> arguments) {
          if (sql.contains("FROM gadgets")
              && arguments.size() == 1
              && tokenHash.equals(arguments.get(0))) {
            return List.of(
                new SqlRow(
                    Map.of(
                        "name", "laptop-agent",
                        "provider", "nixos",
                        "token_hash", tokenHash)));
          }
          return List.of();
        }

        @Override
        public <T> T transaction(Supplier<T> work) {
          throw new AssertionError("unexpected SQL");
        }
      };
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertArrayEquals(byte[] expected, byte[] actual) {
    if (!java.util.Arrays.equals(expected, actual)) {
      throw new AssertionError("byte arrays differ");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
