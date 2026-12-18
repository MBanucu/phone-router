package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** JVM tests for replaying missed endpoint events when a subscriber reconnects with `since`. */
public final class EventsReplayTest {
  private static final String RFC_KEY = "dGhlIHNhbXBsZSBub25jZQ==";
  private static final int OPCODE_TEXT = 0x1;
  private static final int OPCODE_CLOSE = 0x8;

  public static void main(String[] args) throws Exception {
    missedEventReplayedAfterReconnect();
    reconnectAtCurrentGenerationHasNoReplay();
    cursorBeyondReplayWindowFallsBackToSnapshot();
    invalidSinceIsRejected();
    System.out.println("PASS EventsReplayTest");
  }

  private static void missedEventReplayedAfterReconnect() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      fixture.endpoints().flip(endpoint("herdr", "https://herdr.example"));
      disconnectAfterSubscribe(server, fixture.laptopToken().token(), "{\"services\":[\"herdr\"]}");

      fixture.endpoints().flip(endpoint("herdr", "https://rotated.example"));

      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{\"services\":[\"herdr\"],\"since\":{\"herdr\":1}}");
        JsonObject ack = readJson(socket.getInputStream());
        assertEquals("subscribed", ack.requireString("type"));
        assertSnapshot(readJson(socket.getInputStream()));

        Frame replayed = readFrame(socket.getInputStream());
        assertEquals(OPCODE_TEXT, replayed.opcode());
        JsonObject event = JsonObject.parse(text(replayed));
        assertEquals("endpoint.changed", event.requireString("type"));
        assertEquals("herdr", event.requireString("service"));
        assertEquals(2L, event.requireLong("generation"));
        assertEquals("https://rotated.example", event.requireString("endpoint"));
        assertTrue(event.requireLong("seq") > 0L, "replayed event needs a sequence number");
        sendClose(socket);
        assertEquals(OPCODE_CLOSE, readFrame(socket.getInputStream()).opcode());
      } finally {
        socket.close();
      }
    }
  }

  private static void reconnectAtCurrentGenerationHasNoReplay() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      fixture.endpoints().flip(endpoint("herdr", "https://herdr.example"));
      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{\"services\":[\"herdr\"],\"since\":{\"herdr\":1}}");
        JsonObject ack = readJson(socket.getInputStream());
        assertEquals("subscribed", ack.requireString("type"));
        assertSnapshot(readJson(socket.getInputStream()));

        sendClose(socket);
        Frame next = readFrame(socket.getInputStream());
        assertEquals(OPCODE_CLOSE, next.opcode());
        assertEquals(1000, closeStatus(next));
      } finally {
        socket.close();
      }
    }
  }

  private static void cursorBeyondReplayWindowFallsBackToSnapshot() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      fixture.endpoints().flip(endpoint("herdr", "https://one.example"));
      fixture.backdateLoggedEvents();
      fixture.endpoints().flip(endpoint("herdr", "https://two.example"));

      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{\"services\":[\"herdr\"],\"since\":{\"herdr\":0}}");
        JsonObject ack = readJson(socket.getInputStream());
        assertEquals("subscribed", ack.requireString("type"));
        Frame snapshotFrame = readFrame(socket.getInputStream());
        assertEquals(OPCODE_TEXT, snapshotFrame.opcode());
        String snapshotJson = text(snapshotFrame);
        JsonObject snapshot = JsonObject.parse(snapshotJson);
        assertEquals("snapshot", snapshot.requireString("type"));
        JsonObject entry = snapshot.requireObjectList("services").get(0);
        assertEquals("herdr", entry.requireString("service"));
        assertEquals(2L, entry.requireLong("generation"));
        assertEquals("https://two.example", entry.requireString("endpoint"));
        assertTrue(
            snapshotJson.contains("\"resync\":true"),
            "snapshot should mark replay fallback: " + snapshotJson);

        sendClose(socket);
        Frame next = readFrame(socket.getInputStream());
        assertEquals(OPCODE_CLOSE, next.opcode());
        assertEquals(1000, closeStatus(next));
      } finally {
        socket.close();
      }
    }
  }

  private static void invalidSinceIsRejected() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{\"services\":[\"herdr\"],\"since\":{\"herdr\":\"one\"}}");
        JsonObject error = readJson(socket.getInputStream());
        assertEquals("error", error.requireString("type"));
        assertEquals("bad_request", error.requireString("code"));
        Frame close = readFrame(socket.getInputStream());
        assertEquals(OPCODE_CLOSE, close.opcode());
        assertEquals(1002, closeStatus(close));
      } finally {
        socket.close();
      }
    }
  }

  private static void assertSnapshot(JsonObject frame) {
    assertEquals("snapshot", frame.requireString("type"));
  }

  private static void disconnectAfterSubscribe(HttpServer server, String token, String subscribe)
      throws IOException {
    Socket socket = upgradedSocket(server, token);
    try {
      sendText(socket, subscribe);
      JsonObject ack = readJson(socket.getInputStream());
      assertEquals("subscribed", ack.requireString("type"));
      assertSnapshot(readJson(socket.getInputStream()));
      sendClose(socket);
      Frame close = readFrame(socket.getInputStream());
      assertEquals(OPCODE_CLOSE, close.opcode());
      assertEquals(1000, closeStatus(close));
    } finally {
      socket.close();
    }
  }

  private static final class Fixture implements AutoCloseable {
    private final Path directory;
    private final GadgetToken laptopToken = GadgetToken.generate();
    private final GadgetToken orphanToken = GadgetToken.generate();
    private final SqliteCliDatabase database;
    private final HttpServer.Handler handler;

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-events-replay");
      database = new SqliteCliDatabase(directory.resolve("events.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
      gadgets.create(
          new Gadget("laptop-agent", Provider.NIXOS, Optional.of(laptopToken.tokenHash())));
      gadgets.create(
          new Gadget(
              "phone-agent", Provider.TERMUX, Optional.of(GadgetToken.generate().tokenHash())));
      Set<String> acceptedTokens = Set.of(laptopToken.token(), orphanToken.token());
      TokenVerifier verifier = acceptedTokens::contains;
      RouterHandler router =
          new RouterHandler(
              database, new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime), verifier);
      this.handler = new TokenAuth(router, verifier);
    }

    GadgetToken laptopToken() {
      return laptopToken;
    }

    SqliteEndpointDao endpoints() {
      return new SqliteEndpointDao(database);
    }

    void backdateLoggedEvents() {
      database.execute(
          "UPDATE " + RegistrySchema.EVENT_LOG_TABLE + " SET occurred_at = 0", List.of());
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
      server.start();
      return server;
    }

    @Override
    public void close() throws IOException {
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(path);
        }
      }
    }
  }

  private static Endpoint endpoint(String service, String address) {
    return new Endpoint(
        service,
        "laptop-agent",
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        1_700_000_000_000L,
        1_700_000_300_000L,
        EndpointHealth.HEALTHY,
        1_700_000_100_000L,
        Optional.empty(),
        List.of());
  }

  private static String upgradeRequest(String token) {
    StringBuilder request = new StringBuilder();
    request.append("GET /_events HTTP/1.1\r\n");
    request.append("Host: localhost\r\n");
    request.append("Upgrade: websocket\r\n");
    request.append("Connection: Upgrade\r\n");
    request.append("Sec-WebSocket-Key: ").append(RFC_KEY).append("\r\n");
    request.append("Sec-WebSocket-Version: 13\r\n");
    request.append("Authorization: Bearer ").append(token).append("\r\n");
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
    send(socket, upgradeRequest(token));
    String head = readHead(socket.getInputStream());
    assertTrue(head.startsWith("HTTP/1.1 101 Switching Protocols\r\n"), "101 status: " + head);
    return socket;
  }

  private static void sendText(Socket socket, String text) throws IOException {
    send(socket, maskedFrame(OPCODE_TEXT, text.getBytes(StandardCharsets.UTF_8)));
  }

  private static void sendClose(Socket socket) throws IOException {
    send(socket, maskedFrame(OPCODE_CLOSE, new byte[] {0x03, (byte) 0xE8}));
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

  private static JsonObject readJson(InputStream in) throws IOException {
    Frame frame = readFrame(in);
    assertEquals(OPCODE_TEXT, frame.opcode());
    return JsonObject.parse(text(frame));
  }

  private static String text(Frame frame) {
    return new String(frame.payload(), StandardCharsets.UTF_8);
  }

  private static int closeStatus(Frame close) {
    byte[] payload = close.payload();
    if (payload.length < 2) {
      throw new AssertionError("close frame without status code");
    }
    return ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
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
