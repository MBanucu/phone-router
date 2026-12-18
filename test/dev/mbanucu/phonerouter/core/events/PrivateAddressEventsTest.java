package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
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
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Leak-matrix tests for /_events snapshot, replay, live push and SSE streams. */
public final class PrivateAddressEventsTest {
  private static final long NOW = 4_000_000_000_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;
  private static final String DIRECTORY_TOKEN = "directory-secret";
  private static final String PUBLIC_TUNNEL = "https://tunnel.example";
  private static final List<String> PRIVATE_VALUES =
      List.of("127.0.0.1:7681", "192.168.43.10:7681", "10.0.0.5:7681", "10.0.0.9:9999");

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-private-events-test");
    try {
      websocketRejectsUnauthorizedCallersWithoutPrivateData(directory.resolve("reject.db"));
      websocketOwnerSeesSnapshotReplayAndLivePrivatePaths(directory.resolve("owner.db"));
      sseLeakMatrixPerCaller(directory.resolve("sse.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS PrivateAddressEventsTest");
  }

  private static void websocketRejectsUnauthorizedCallersWithoutPrivateData(Path databaseFile)
      throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      Response anon = fixture.router.handle(new Request("GET", "/_events", Map.of(), new byte[0]));
      assertEquals(401, anon.status());
      assertNoPrivate(new String(anon.body(), StandardCharsets.UTF_8), "anon /_events");

      assertForbiddenWithoutPrivate(server, fixture.otherToken, fixture);
      assertForbiddenWithoutPrivate(server, DIRECTORY_TOKEN, fixture);
    }
  }

  private static void websocketOwnerSeesSnapshotReplayAndLivePrivatePaths(Path databaseFile)
      throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      Socket replaySocket =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.ownerToken);
      try {
        TestWebSocketClient.sendText(
            replaySocket, "{\"services\":[\"herdr\"],\"since\":{\"herdr\":0}}");
        JsonObject ack = readJson(replaySocket.getInputStream());
        assertEquals("subscribed", ack.requireString("type"));
        String snapshot =
            new String(
                TestWebSocketClient.readFrame(replaySocket.getInputStream()).payload(),
                StandardCharsets.UTF_8);
        assertPrivatePresent(snapshot, "owner snapshot");
        String replay =
            new String(
                TestWebSocketClient.readFrame(replaySocket.getInputStream()).payload(),
                StandardCharsets.UTF_8);
        assertPrivatePresent(replay, "owner replay");
        TestWebSocketClient.sendClose(replaySocket);
      } finally {
        replaySocket.close();
      }

      Socket liveSocket =
          TestWebSocketClient.upgradedSocket(server, "/_events", fixture.ownerToken);
      try {
        TestWebSocketClient.sendText(liveSocket, "{\"services\":[\"herdr\"]}");
        assertEquals("subscribed", readJson(liveSocket.getInputStream()).requireString("type"));
        assertPrivatePresent(
            new String(
                TestWebSocketClient.readFrame(liveSocket.getInputStream()).payload(),
                StandardCharsets.UTF_8),
            "owner live snapshot");
        fixture.endpoints.flip(endpoint("herdr", "laptop-agent", "https://rotated.example"));
        String live =
            new String(
                TestWebSocketClient.readFrame(liveSocket.getInputStream()).payload(),
                StandardCharsets.UTF_8);
        assertPrivatePresent(live, "owner live push");
        TestWebSocketClient.sendClose(liveSocket);
      } finally {
        liveSocket.close();
      }
    }
  }

  private static void sseLeakMatrixPerCaller(Path databaseFile) throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      Response anon = request(server, "GET", "/_events/sse?service=herdr", Map.of());
      assertEquals(401, anon.status());
      assertNoPrivate(new String(anon.body(), StandardCharsets.UTF_8), "anon sse");

      String otherTicket = issueTicket(server, fixture.otherToken);
      Response other =
          request(server, "GET", "/_events/sse?ticket=" + otherTicket + "&service=herdr", Map.of());
      assertEquals(403, other.status());
      assertNoPrivate(new String(other.body(), StandardCharsets.UTF_8), "other sse");

      String directoryTicket = issueTicket(server, DIRECTORY_TOKEN);
      Response directory =
          request(
              server, "GET", "/_events/sse?ticket=" + directoryTicket + "&service=herdr", Map.of());
      assertEquals(403, directory.status());
      assertNoPrivate(new String(directory.body(), StandardCharsets.UTF_8), "directory sse");

      String ownerTicket = issueTicket(server, fixture.ownerToken);
      try (Socket socket =
          openSse(server, "/_events/sse?ticket=" + ownerTicket + "&service=herdr&since=herdr:0")) {
        String snapshot = readSseEvent(socket.getInputStream()).data();
        assertPrivatePresent(snapshot, "owner sse snapshot");
        String replay = readSseEvent(socket.getInputStream()).data();
        assertPrivatePresent(replay, "owner sse replay");
      }

      String liveTicket = issueTicket(server, fixture.ownerToken);
      try (Socket socket =
          openSse(server, "/_events/sse?ticket=" + liveTicket + "&service=herdr")) {
        assertPrivatePresent(
            readSseEvent(socket.getInputStream()).data(), "owner sse live snapshot");
        fixture.endpoints.flip(endpoint("herdr", "laptop-agent", "https://later.example"));
        String live = readSseEvent(socket.getInputStream()).data();
        assertPrivatePresent(live, "owner sse live");
      }
    }
  }

  private static void assertForbiddenWithoutPrivate(
      HttpServer server, String token, Fixture fixture) throws Exception {
    try (Socket socket = TestWebSocketClient.upgradedSocket(server, "/_events", token)) {
      TestWebSocketClient.sendText(socket, "{\"services\":[\"herdr\"]}");
      Frame error = TestWebSocketClient.readFrame(socket.getInputStream());
      String errorText = new String(error.payload(), StandardCharsets.UTF_8);
      JsonObject parsed = JsonObject.parse(errorText);
      assertEquals("error", parsed.requireString("type"));
      assertEquals("forbidden", parsed.requireString("code"));
      assertNoPrivate(errorText, "forbidden error frame");
      Frame close = TestWebSocketClient.readFrame(socket.getInputStream());
      assertEquals(TestWebSocketClient.OPCODE_CLOSE, close.opcode());
      assertEquals(1008, TestWebSocketClient.closeStatus(close));
    }
  }

  private static String issueTicket(HttpServer server, String token) throws Exception {
    Response response =
        request(server, "POST", "/_events/ticket", Map.of("Authorization", "Bearer " + token));
    assertEquals(200, response.status());
    return JsonObject.parse(new String(response.body(), StandardCharsets.UTF_8))
        .requireString("ticket");
  }

  private static JsonObject readJson(InputStream in) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(in);
    assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
    return JsonObject.parse(new String(frame.payload(), StandardCharsets.UTF_8));
  }

  private static Response request(
      HttpServer server, String method, String target, Map<String, String> headers)
      throws IOException {
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
      socket.setSoTimeout(3000);
      StringBuilder request = new StringBuilder();
      request.append(method).append(' ').append(target).append(" HTTP/1.1\r\n");
      request.append("Host: localhost\r\n");
      for (Map.Entry<String, String> header : headers.entrySet()) {
        request.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
      }
      request.append("\r\n");
      socket.getOutputStream().write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
      socket.getOutputStream().flush();
      String head = TestWebSocketClient.readHead(socket.getInputStream());
      String statusLine = head.substring(0, head.indexOf("\r\n"));
      int status = Integer.parseInt(statusLine.split(" ")[1]);
      ByteArrayOutputStream body = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int read;
      while ((read = socket.getInputStream().read(buffer)) != -1) {
        body.write(buffer, 0, read);
      }
      return new Response(status, TestWebSocketClient.headers(head), body.toByteArray());
    }
  }

  private static Socket openSse(HttpServer server, String target) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port());
    socket.setSoTimeout(3000);
    String request = "GET " + target + " HTTP/1.1\r\nHost: localhost\r\n\r\n";
    socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
    socket.getOutputStream().flush();
    String head = TestWebSocketClient.readHead(socket.getInputStream());
    if (!head.startsWith("HTTP/1.1 200 OK\r\n")) {
      throw new AssertionError("SSE status: " + head);
    }
    return socket;
  }

  private static SseEvent readSseEvent(InputStream in) throws IOException {
    String id = "";
    String event = "";
    StringBuilder data = new StringBuilder();
    while (true) {
      String line = readLine(in);
      if (line.isEmpty()) {
        if (event.isEmpty() && data.length() == 0) {
          continue;
        }
        return new SseEvent(id, event, data.toString());
      }
      if (line.startsWith(":")) {
        continue;
      }
      int colon = line.indexOf(':');
      String field = colon < 0 ? line : line.substring(0, colon);
      String value = colon < 0 ? "" : line.substring(colon + 1);
      if (value.startsWith(" ")) {
        value = value.substring(1);
      }
      switch (field) {
        case "id":
          id = value;
          break;
        case "event":
          event = value;
          break;
        case "data":
          if (data.length() > 0) {
            data.append('\n');
          }
          data.append(value);
          break;
        default:
          break;
      }
    }
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    while (true) {
      int b = in.read();
      if (b == -1) {
        throw new AssertionError("stream closed before event");
      }
      if (b == '\n') {
        break;
      }
      line.write(b);
    }
    String text = line.toString(StandardCharsets.UTF_8);
    return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
  }

  private static void assertPrivatePresent(String body, String label) {
    for (String value : PRIVATE_VALUES) {
      if (!body.contains(value)) {
        throw new AssertionError(label + " lost private value <" + value + "> in <" + body + ">");
      }
    }
    if (!body.contains(PUBLIC_TUNNEL)) {
      throw new AssertionError(label + " lost public candidate: " + body);
    }
  }

  private static void assertNoPrivate(String body, String label) {
    for (String value : PRIVATE_VALUES) {
      if (body.contains(value)) {
        throw new AssertionError(label + " leaked <" + value + "> in <" + body + ">");
      }
    }
  }

  private record SseEvent(String id, String event, String data) {}

  private static final class Fixture implements AutoCloseable {
    final Path directory;
    final SqliteCliDatabase database;
    final GadgetToken ownerGadgetToken = GadgetToken.generate();
    final GadgetToken otherGadgetToken = GadgetToken.generate();
    final String ownerToken = ownerGadgetToken.token();
    final String otherToken = otherGadgetToken.token();
    final SqliteEndpointDao endpoints;
    final RouterHandler router;

    Fixture(Path databaseFile) throws IOException {
      directory = databaseFile.getParent();
      database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      SqliteGadgetDao gadgets = new SqliteGadgetDao(database);
      gadgets.create(
          new Gadget("laptop-agent", Provider.NIXOS, Optional.of(ownerGadgetToken.tokenHash())));
      gadgets.create(
          new Gadget("phone-agent", Provider.TERMUX, Optional.of(otherGadgetToken.tokenHash())));
      EventHub hub = new EventHub();
      endpoints = new SqliteEndpointDao(database, hub);
      endpoints.flip(endpoint("herdr", "laptop-agent", "https://herdr.example"));
      endpoints.flip(endpoint("notes", "phone-agent", "https://notes.example"));
      router =
          new RouterHandler(
              database,
              new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime),
              DIRECTORY_TOKEN::equals,
              hub);
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, router);
      server.start();
      return server;
    }

    @Override
    public void close() throws IOException {
      // Temp directory cleanup happens in the test main finally block.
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
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.of("http://10.0.0.5:7681"),
        List.of(
            new Candidate(CandidateKind.LOOPBACK, "127.0.0.1:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.HOTSPOT, "192.168.43.10:7681", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, "10.0.0.9:9999", 60, EXPIRES_AT),
            new Candidate(CandidateKind.TUNNEL, PUBLIC_TUNNEL, 60, EXPIRES_AT)));
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }
}
