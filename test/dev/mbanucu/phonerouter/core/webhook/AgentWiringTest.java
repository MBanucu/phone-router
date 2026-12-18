package dev.mbanucu.phonerouter.core.webhook;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.agent.AgentCommand;
import dev.mbanucu.phonerouter.core.agent.CommandAck;
import dev.mbanucu.phonerouter.core.agent.CommandType;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM end-to-end tests for the wired /_agent protocol, webhooks, commands, and lease expiry. */
public final class AgentWiringTest {
  private static final String GADGET = "laptop-agent";
  private static final String SERVICE = "herdr";
  private static final String SECRET = "webhook-shared-secret";
  private static final long NOW = System.currentTimeMillis();
  private static final long LEASE_MILLIS = 60_000L;
  private static final long EXPIRES_AT = NOW + 300_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-agent-wiring-test");
    try {
      manifestRegisterResolveHeartbeatCommandAckAndWebhook(directory.resolve("flow.db"));
      reconnectKeepsGeneration(directory.resolve("reconnect.db"));
      noHeartbeatWithdrawsEndpointAfterLease(directory.resolve("expiry.db"));
      tickEscalatesOverdueCommand(directory.resolve("escalate.db"));
      unknownMessageTypeGetsErrorFrame(directory.resolve("unknown.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AgentWiringTest");
  }

  private static void manifestRegisterResolveHeartbeatCommandAckAndWebhook(Path databaseFile)
      throws Exception {
    try (Fixture fixture = new Fixture(databaseFile)) {
      Receiver receiver = new Receiver(SECRET);
      try (HttpServer receiverServer = receiverServer(receiver);
          HttpServer server = fixture.server()) {
        fixture.receiverPort.set(receiverServer.port());
        fixture
            .router
            .webhooks()
            .subscribe(
                new WebhookSubscription(
                    SERVICE, "http://127.0.0.1:" + receiverServer.port() + "/hook", SECRET));
        try (Socket socket =
            TestWebSocketClient.upgradedSocket(server, "/_agent", fixture.token.token())) {
          JsonObject admission = sendManifest(socket, fixture, SERVICE);
          assertEquals(true, admission.optionalBoolean("admitted").orElse(false));

          sendRegister(socket, SERVICE, "https://herdr.example");
          sendManifest(socket, fixture, "probe");
          Response resolved = awaitResolve(fixture.router, SERVICE, 200);
          assertContains("\"endpoint\":\"https://herdr.example\"", bodyText(resolved));
          assertContains("\"generation\":1", bodyText(resolved));

          awaitWebhook(receiver);
          assertEquals("POST", receiver.method());
          assertEquals("/hook", receiver.path());
          assertContains("\"type\":\"endpoint.changed\"", receiver.body());
          assertContains("\"service\":\"herdr\"", receiver.body());
          assertTrue(receiver.signatureValid(SECRET), "webhook HMAC must verify");

          fixture.now[0] = NOW + 30_000L;
          sendHeartbeat(socket, SERVICE, 1L, "healthy");
          sendManifest(socket, fixture, "probe");
          awaitLeaseExpiry(fixture, SERVICE, NOW + 30_000L + LEASE_MILLIS);

          long commandDeadline = NOW + 35_000L;
          AgentCommand command =
              fixture
                  .router
                  .agents()
                  .order(SERVICE, CommandType.ROTATE_NOW, commandDeadline)
                  .orElseThrow();
          JsonObject issued = readJson(socket);
          assertEquals("command", issued.requireString("type"));
          assertEquals(command.commandId(), issued.requireString("commandId"));
          assertEquals("rotate-now", issued.requireString("command"));
          assertEquals(SERVICE, issued.requireString("service"));

          TestWebSocketClient.sendText(
              socket, new CommandAck(command.commandId(), SERVICE).toJson());
          sendManifest(socket, fixture, "probe");

          fixture.now[0] = NOW + LEASE_MILLIS;
          fixture.router.tick(fixture.now[0]);
          assertEquals(200, resolve(fixture.router, SERVICE).status());

          fixture.now[0] = NOW + 30_000L + LEASE_MILLIS;
          fixture.router.tick(fixture.now[0]);
          assertEquals(404, resolve(fixture.router, SERVICE).status());
        }
      }
    }
  }

  private static void reconnectKeepsGeneration(Path databaseFile) throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      try (Socket socket =
          TestWebSocketClient.upgradedSocket(server, "/_agent", fixture.token.token())) {
        JsonObject admission = sendManifest(socket, fixture, SERVICE);
        assertEquals(true, admission.optionalBoolean("admitted").orElse(false));
        sendRegister(socket, SERVICE, "https://herdr.example");
        sendManifest(socket, fixture, "probe");
        awaitResolve(fixture.router, SERVICE, 200);

        String leaseJson = admission.optionalObject("lease").toString();
        String reconnect =
            "{\"type\":\"reconnect\",\"service\":\""
                + SERVICE
                + "\",\"provider\":\"cloudflare-quick\",\"endpoint\":\"https://herdr.example\","
                + "\"expiresAt\":"
                + EXPIRES_AT
                + ",\"candidates\":[],\"tunnelOwner\":\"supervised\",\"lease\":{"
                + "\"leaseId\":\""
                + admission.optionalObject("lease").get("leaseId")
                + "\",\"generation\":1,\"rotateBy\":"
                + admission.optionalObject("lease").get("rotateBy")
                + "}}";
        TestWebSocketClient.sendText(socket, reconnect);
        sendManifest(socket, fixture, "probe");

        Response resolved = awaitResolve(fixture.router, SERVICE, 200);
        assertContains("\"generation\":1", bodyText(resolved));
        assertEquals(Optional.of(1L), generationOf(fixture, SERVICE));
        assertTrue(leaseJson.contains("leaseId"), "admission lease must be present");
      }
    }
  }

  private static void noHeartbeatWithdrawsEndpointAfterLease(Path databaseFile) throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      try (Socket socket =
          TestWebSocketClient.upgradedSocket(server, "/_agent", fixture.token.token())) {
        sendManifest(socket, fixture, SERVICE);
        sendRegister(socket, SERVICE, "https://herdr.example");
        sendManifest(socket, fixture, "probe");
        awaitResolve(fixture.router, SERVICE, 200);

        fixture.now[0] = NOW + LEASE_MILLIS - 1L;
        fixture.router.tick(fixture.now[0]);
        assertEquals(200, resolve(fixture.router, SERVICE).status());

        fixture.now[0] = NOW + LEASE_MILLIS;
        fixture.router.tick(fixture.now[0]);
        assertEquals(404, resolve(fixture.router, SERVICE).status());
      }
    }
  }

  private static void tickEscalatesOverdueCommand(Path databaseFile) throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      try (Socket socket =
          TestWebSocketClient.upgradedSocket(server, "/_agent", fixture.token.token())) {
        sendManifest(socket, fixture, SERVICE);
        sendRegister(socket, SERVICE, "https://herdr.example");
        sendManifest(socket, fixture, "probe");
        awaitResolve(fixture.router, SERVICE, 200);

        long deadline = NOW + 5_000L;
        fixture.router.agents().order(SERVICE, CommandType.TEARDOWN, deadline);
        JsonObject command = readJson(socket);
        assertEquals("teardown", command.requireString("command"));

        fixture.now[0] = deadline;
        fixture.router.tick(fixture.now[0]);
        assertEquals(404, resolve(fixture.router, SERVICE).status());
      }
    }
  }

  private static void unknownMessageTypeGetsErrorFrame(Path databaseFile) throws Exception {
    try (Fixture fixture = new Fixture(databaseFile);
        HttpServer server = fixture.server()) {
      try (Socket socket =
          TestWebSocketClient.upgradedSocket(server, "/_agent", fixture.token.token())) {
        TestWebSocketClient.sendText(socket, "{\"type\":\"mystery\"}");
        JsonObject error = readJson(socket);

        assertEquals("error", error.requireString("type"));
        assertEquals("bad_request", error.requireString("code"));
        assertContains("unknown message type", error.requireString("reason"));
      }
    }
  }

  private static JsonObject sendManifest(Socket socket, Fixture fixture, String service)
      throws IOException {
    TestWebSocketClient.sendText(
        socket,
        "{\"type\":\"manifest\",\"service\":\""
            + service
            + "\",\"tunnelOwner\":\"supervised\",\"prefer\":[],\"constraints\":{},"
            + "\"upstream\":\"http://127.0.0.1:7681\"}");
    return readJson(socket);
  }

  private static void sendRegister(Socket socket, String service, String endpoint)
      throws IOException {
    TestWebSocketClient.sendText(
        socket,
        "{\"type\":\"register\",\"service\":\""
            + service
            + "\",\"provider\":\"cloudflare-quick\",\"endpoint\":\""
            + endpoint
            + "\",\"expiresAt\":"
            + EXPIRES_AT
            + ",\"candidates\":[]}");
  }

  private static void sendHeartbeat(Socket socket, String service, long generation, String health)
      throws IOException {
    TestWebSocketClient.sendText(
        socket,
        "{\"type\":\"heartbeat\",\"service\":\""
            + service
            + "\",\"generation\":"
            + generation
            + ",\"health\":\""
            + health
            + "\"}");
  }

  private static JsonObject readJson(Socket socket) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
    assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
    return JsonObject.parse(new String(frame.payload(), StandardCharsets.UTF_8));
  }

  private static Response resolve(RouterHandler router, String service) throws Exception {
    return router.handle(new Request("GET", "/_resolve/" + service, Map.of(), new byte[0]));
  }

  private static Response awaitResolve(RouterHandler router, String service, int expectedStatus)
      throws Exception {
    long limit = System.nanoTime() + 2_000_000_000L;
    while (true) {
      Response response;
      try {
        response = resolve(router, service);
      } catch (RuntimeException sqliteCliRace) {
        response = null;
      }
      if (response != null && response.status() == expectedStatus) {
        return response;
      }
      if (System.nanoTime() >= limit) {
        throw new AssertionError("expected resolve status " + expectedStatus);
      }
      Thread.sleep(10);
    }
  }

  private static void awaitLeaseExpiry(Fixture fixture, String service, long expectedExpiry)
      throws InterruptedException {
    SqliteEndpointDao endpoints = new SqliteEndpointDao(fixture.database);
    long limit = System.nanoTime() + 2_000_000_000L;
    while (System.nanoTime() < limit) {
      Optional<Long> expiry;
      try {
        expiry = endpoints.findByService(service).map(endpoint -> endpoint.leaseExpiresAt());
      } catch (RuntimeException sqliteCliRace) {
        expiry = Optional.empty();
      }
      if (expiry.isPresent() && expiry.get() == expectedExpiry) {
        return;
      }
      Thread.sleep(10);
    }
    throw new AssertionError("heartbeat did not renew lease to " + expectedExpiry);
  }

  private static Optional<Long> generationOf(Fixture fixture, String service) {
    return new SqliteEndpointDao(fixture.database)
        .findByService(service)
        .map(endpoint -> endpoint.generation());
  }

  private static void awaitWebhook(Receiver receiver) throws InterruptedException {
    long limit = System.nanoTime() + 2_000_000_000L;
    while (receiver.request() == null && System.nanoTime() < limit) {
      Thread.sleep(10);
    }
    if (receiver.request() == null) {
      throw new AssertionError("webhook was not delivered");
    }
  }

  private static HttpServer receiverServer(Receiver receiver) throws IOException {
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, receiver);
    server.start();
    return server;
  }

  private static final class Receiver implements HttpServer.Handler {
    private final String secret;
    private volatile Request request;

    Receiver(String secret) {
      this.secret = secret;
    }

    @Override
    public Response handle(Request incoming) {
      this.request = incoming;
      return Response.text(200, "ok");
    }

    boolean signatureValid(String expectedSecret) {
      Request received = request;
      String timestamp = received.header(WebhookSignature.TIMESTAMP_HEADER);
      String signature = received.header(WebhookSignature.SIGNATURE_HEADER);
      if (timestamp == null || signature == null) {
        return false;
      }
      return WebhookSignature.matches(
          expectedSecret, Long.parseLong(timestamp), received.bodyText(), signature);
    }

    Request request() {
      return request;
    }

    String method() {
      return request.method();
    }

    String path() {
      return request.path();
    }

    String body() {
      return request.bodyText();
    }
  }

  private static final class Fixture implements AutoCloseable {
    final Path directory;
    final SqliteCliDatabase database;
    final GadgetToken token = GadgetToken.generate();
    final long[] now = {NOW};
    final AtomicInteger receiverPort = new AtomicInteger();
    final RouterHandler router;

    Fixture(Path databaseFile) throws IOException {
      Files.createDirectories(databaseFile.getParent());
      database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      new SqliteGadgetDao(database)
          .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(token.tokenHash())));
      WebhookPoster poster =
          new WebhookPoster(
              () -> now[0],
              (address, port, host, secure) ->
                  new java.net.Socket(InetAddress.getLoopbackAddress(), receiverPort.get()));
      WebhookDelivery delivery =
          new WebhookDelivery(
              poster,
              new WebhookTargetGuard(
                  host -> new InetAddress[] {InetAddress.getByName("93.184.216.34")}),
              WebhookRetryPolicy.defaults(),
              Thread::sleep);
      router =
          new RouterHandler(
              database,
              token.token()::equals,
              new TunnelProviderRegistry(),
              delivery,
              () -> now[0],
              LEASE_MILLIS);
      this.directory = databaseFile.getParent();
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, router);
      server.start();
      return server;
    }

    @Override
    public void close() {
      // SqliteCliDatabase opens short-lived sqlite3 sessions per statement.
    }
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
