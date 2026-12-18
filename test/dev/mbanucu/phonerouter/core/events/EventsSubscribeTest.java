package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/** JVM tests for WSS /_events subscribe and the per-service subscription ACL. */
public final class EventsSubscribeTest {
  private static final String RFC_KEY = "dGhlIHNhbXBsZSBub25jZQ==";
  private static final int OPCODE_TEXT = 0x1;
  private static final int OPCODE_BINARY = 0x2;
  private static final int OPCODE_CLOSE = 0x8;

  public static void main(String[] args) throws Exception {
    upgradeWithoutTokenIsRejected();
    subscribeToOwnedServiceReceivesAckThenSnapshot();
    subscribeToOtherGadgetServiceIsRefused();
    mixedServicesAreRefusedAsAWhole();
    tokenWithoutGadgetIsRefused();
    subscribeWithoutServicesIsRejected();
    malformedJsonIsRejected();
    binarySubscribeIsRejected();
    nonGetMethodIsNotAllowed();
    nonUpgradeGetReturnsUpgradeRequired();
    System.out.println("PASS EventsSubscribeTest");
  }

  private static void upgradeWithoutTokenIsRejected() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server();
        Socket socket = connect(server)) {
      send(socket, upgradeRequest(null));
      String head = readHead(socket.getInputStream());

      assertTrue(head.startsWith("HTTP/1.1 401 Unauthorized\r\n"), "401 status: " + head);
      assertEquals("Bearer", headers(head).get("WWW-Authenticate"));
    }
  }

  private static void subscribeToOwnedServiceReceivesAckThenSnapshot() throws Exception {
    String expectedSnapshot =
        "{\"type\":\"snapshot\",\"services\":[{\"service\":\"herdr\",\"generation\":1,"
            + "\"endpoint\":\"https://herdr.example\",\"provider\":\"cloudflare-quick\","
            + "\"issuedAt\":1700000000000,\"expiresAt\":1700000300000,"
            + "\"health\":\"healthy\",\"candidates\":[]}]}";
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{\"services\":[\"herdr\"]}");
        JsonObject ack =
            JsonObject.parse(
                new String(readFrame(socket.getInputStream()).payload(), StandardCharsets.UTF_8));

        assertEquals("subscribed", ack.requireString("type"));
        assertEquals(List.of("herdr"), ack.optionalStringList("services"));
        Frame snapshot = readFrame(socket.getInputStream());
        assertEquals(OPCODE_TEXT, snapshot.opcode());
        assertEquals(
            expectedSnapshot, new String(snapshot.payload(), StandardCharsets.UTF_8));
        sendClose(socket);
        Frame close = readFrame(socket.getInputStream());
        assertEquals(OPCODE_CLOSE, close.opcode());
        assertEquals(1000, closeStatus(close));
      } finally {
        socket.close();
      }
    }
  }

  private static void subscribeToOtherGadgetServiceIsRefused() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{\"services\":[\"notes\"]}");
        Frame error = readFrame(socket.getInputStream());

        assertEquals(OPCODE_TEXT, error.opcode());
        JsonObject body = JsonObject.parse(new String(error.payload(), StandardCharsets.UTF_8));
        assertEquals("error", body.requireString("type"));
        assertEquals("forbidden", body.requireString("code"));
        assertEquals("notes", body.requireString("service"));
        Frame close = readFrame(socket.getInputStream());
        assertEquals(OPCODE_CLOSE, close.opcode());
        assertEquals(1008, closeStatus(close));
        assertEquals(-1, socket.getInputStream().read());
      } finally {
        socket.close();
      }
    }
  }

  private static void mixedServicesAreRefusedAsAWhole() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{\"services\":[\"herdr\",\"notes\"]}");
        Frame error = readFrame(socket.getInputStream());

        JsonObject body = JsonObject.parse(new String(error.payload(), StandardCharsets.UTF_8));
        assertEquals("forbidden", body.requireString("code"));
        assertEquals("notes", body.requireString("service"));
        Frame close = readFrame(socket.getInputStream());
        assertEquals(OPCODE_CLOSE, close.opcode());
        assertEquals(1008, closeStatus(close));
      } finally {
        socket.close();
      }
    }
  }

  private static void tokenWithoutGadgetIsRefused() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.orphanToken().token());
      try {
        sendText(socket, "{\"services\":[\"herdr\"]}");
        JsonObject body =
            JsonObject.parse(
                new String(readFrame(socket.getInputStream()).payload(), StandardCharsets.UTF_8));

        assertEquals("forbidden", body.requireString("code"));
        assertEquals("herdr", body.requireString("service"));
        Frame close = readFrame(socket.getInputStream());
        assertEquals(OPCODE_CLOSE, close.opcode());
        assertEquals(1008, closeStatus(close));
      } finally {
        socket.close();
      }
    }
  }

  private static void subscribeWithoutServicesIsRejected() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{\"services\":[]}");
        assertBadRequestThenClose(socket);
      } finally {
        socket.close();
      }
    }
  }

  private static void malformedJsonIsRejected() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        sendText(socket, "{not json");
        assertBadRequestThenClose(socket);
      } finally {
        socket.close();
      }
    }
  }

  private static void binarySubscribeIsRejected() throws Exception {
    try (Fixture fixture = new Fixture();
        HttpServer server = fixture.server()) {
      Socket socket = upgradedSocket(server, fixture.laptopToken().token());
      try {
        send(
            socket,
            maskedFrame(
                OPCODE_BINARY, "{\"services\":[\"herdr\"]}".getBytes(StandardCharsets.UTF_8)));
        Frame error = readFrame(socket.getInputStream());

        JsonObject body = JsonObject.parse(new String(error.payload(), StandardCharsets.UTF_8));
        assertEquals("bad_request", body.requireString("code"));
        Frame close = readFrame(socket.getInputStream());
        assertEquals(OPCODE_CLOSE, close.opcode());
        assertEquals(1003, closeStatus(close));
      } finally {
        socket.close();
      }
    }
  }

  private static void nonGetMethodIsNotAllowed() throws Exception {
    Fixture fixture = new Fixture();

    Response response =
        fixture.handle(
            new Request(
                "POST",
                "/_events",
                Map.of("Authorization", "Bearer " + fixture.laptopToken().token()),
                new byte[0]));

    assertEquals(405, response.status());
    assertEquals("GET", response.headers().get("Allow"));
  }

  private static void nonUpgradeGetReturnsUpgradeRequired() throws Exception {
    Fixture fixture = new Fixture();

    Response response =
        fixture.handle(
            new Request(
                "GET",
                "/_events",
                Map.of("Authorization", "Bearer " + fixture.laptopToken().token()),
                new byte[0]));

    assertEquals(426, response.status());
    assertEquals("websocket", response.headers().get("Upgrade"));
  }

  private static void assertBadRequestThenClose(Socket socket) throws IOException {
    Frame error = readFrame(socket.getInputStream());
    assertEquals(OPCODE_TEXT, error.opcode());
    JsonObject body = JsonObject.parse(new String(error.payload(), StandardCharsets.UTF_8));
    assertEquals("error", body.requireString("type"));
    assertEquals("bad_request", body.requireString("code"));
    Frame close = readFrame(socket.getInputStream());
    assertEquals(OPCODE_CLOSE, close.opcode());
    assertEquals(1002, closeStatus(close));
  }

  private static final class Fixture implements AutoCloseable {
    private final Path directory;
    private final GadgetToken laptopToken = GadgetToken.generate();
    private final GadgetToken orphanToken = GadgetToken.generate();
    private final HttpServer.Handler handler;

    Fixture() throws IOException {
      directory = Files.createTempDirectory("phone-router-events-test");
      SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("events.db"));
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
      gadgets.create(
          new Gadget("laptop-agent", Provider.NIXOS, Optional.of(laptopToken.tokenHash())));
      gadgets.create(
          new Gadget(
              "phone-agent", Provider.TERMUX, Optional.of(GadgetToken.generate().tokenHash())));
      SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
      endpoints.flip(endpoint("herdr", "laptop-agent", "https://herdr.example"));
      endpoints.flip(endpoint("notes", "phone-agent", "https://notes.example"));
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

    GadgetToken orphanToken() {
      return orphanToken;
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
      server.start();
      return server;
    }

    Response handle(Request request) throws Exception {
      return handler.handle(request);
    }

    @Override
    public void close() throws IOException {
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(path);
        }
      }
    }

    private static Endpoint endpoint(String service, String gadget, String address) {
      return new Endpoint(
          service,
          gadget,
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
  }

  private static String upgradeRequest(String token) {
    StringBuilder request = new StringBuilder();
    request.append("GET /_events HTTP/1.1\r\n");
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
