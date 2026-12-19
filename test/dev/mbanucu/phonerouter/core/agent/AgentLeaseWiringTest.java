package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient;
import dev.mbanucu.phonerouter.core.http.TestWebSocketClient.Frame;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.lease.LeaseState;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.CloudflaredRunner;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import dev.mbanucu.phonerouter.core.webhook.WebhookDelivery;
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
import java.util.concurrent.atomic.AtomicLong;

/** JVM wiring tests for directory-owned lease control through /_agent and the 1 s tick. */
public final class AgentLeaseWiringTest {
  private static final String GADGET = "laptop-agent";
  private static final String SERVICE = "herdr";
  private static final long LEASE_MILLIS = 60_000L;
  private static final long NOW = System.currentTimeMillis();
  private static final long EXPIRES_AT = NOW + 3_600_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-agent-lease-wiring-test");
    try {
      armsProviderRotatesThroughTickAndRetiresDrainingOnAck(directory.resolve("rotation.db"));
      expiresAndRevokesAndShutsDownLeases(directory.resolve("lifecycle.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AgentLeaseWiringTest");
  }

  private static void armsProviderRotatesThroughTickAndRetiresDrainingOnAck(Path databaseFile)
      throws Exception {
    Fixture fixture = fixture(databaseFile);
    try (HttpServer server = fixture.server();
        Socket socket =
            TestWebSocketClient.upgradedSocket(server, "/_agent", fixture.token.token())) {
      JsonObject admission = sendManifest(socket, fixture, SERVICE);
      String leaseJson = Json.stringify(admission.optionalObject("lease"));
      assertContains("\"providers\":[\"cloudflare-quick\"]", leaseJson);
      assertContains("\"templates\":[", leaseJson);
      assertContains("\"directoryRotation\":true", leaseJson);

      sendRegister(socket, "https://one.example");
      sync(socket, fixture);
      assertEquals(200, resolve(fixture.router, fixture.token));
      assertEquals(
          LeaseState.ACTIVE,
          fixture.router.agents().leaseController().lease(SERVICE).orElseThrow().state());

      fixture.now.set(NOW + 5_000L);
      sendHeartbeat(socket, 1L, "healthy");
      sync(socket, fixture);
      fixture.now.set(NOW + LEASE_MILLIS);
      fixture.router.tick(fixture.now.get());
      JsonObject command = readJson(socket);
      assertEquals("command", command.requireString("type"));
      assertEquals("supervise", command.requireString("command"));
      assertEquals(List.of("cloudflare-quick"), command.requireStringList("providers"));

      fixture.now.set(NOW + LEASE_MILLIS + 5_000L);
      sendRegister(socket, "https://two.example");
      sync(socket, fixture);
      assertEquals(
          LeaseState.ACTIVE,
          fixture.router.agents().leaseController().lease(SERVICE, 2L).orElseThrow().state());
      TestWebSocketClient.sendText(
          socket, new CommandAck(command.requireString("commandId"), SERVICE).toJson());
      sync(socket, fixture);
      assertEquals(
          LeaseState.RETIRED,
          fixture.router.agents().leaseController().lease(SERVICE, 1L).orElseThrow().state());

      sendHeartbeat(socket, 1L, "healthy");
      sync(socket, fixture);
      assertEquals(
          fixture.now.get() + LEASE_MILLIS,
          fixture.router.agents().leaseController().lease(SERVICE).orElseThrow().leaseExpiresAt());
      fixture.now.set(NOW + LEASE_MILLIS + 30_000L);
      fixture.router.tick(fixture.now.get());
      assertEquals(200, resolve(fixture.router, fixture.token));
    }
  }

  private static void expiresAndRevokesAndShutsDownLeases(Path databaseFile) throws Exception {
    Fixture first = fixture(databaseFile);
    try (HttpServer server = first.server();
        Socket socket =
            TestWebSocketClient.upgradedSocket(server, "/_agent", first.token.token())) {
      sendManifest(socket, first, SERVICE);
      sendRegister(socket, "https://one.example");
      sync(socket, first);
      assertEquals(200, resolve(first.router, first.token));
      first.now.set(NOW + LEASE_MILLIS);
      first.router.tick(first.now.get());
      assertEquals(
          LeaseState.RETIRED,
          first.router.agents().leaseController().lease(SERVICE).orElseThrow().state());
      assertEquals(404, resolve(first.router, first.token));
    }

    Fixture second = fixture(databaseFile.resolveSibling("second.db"));
    try (HttpServer server = second.server();
        Socket socket =
            TestWebSocketClient.upgradedSocket(server, "/_agent", second.token.token())) {
      sendManifest(socket, second, SERVICE);
      sendRegister(socket, "https://two.example");
      sync(socket, second);
      second.router.agents().revokeGadget(GADGET, NOW + 15_000L);
      assertEquals(
          LeaseState.RETIRED,
          second.router.agents().leaseController().lease(SERVICE).orElseThrow().state());
      second.router.agents().shutdown();
    }
  }

  private static void sync(Socket socket, Fixture fixture) throws IOException {
    sendManifest(socket, fixture, "probe");
  }

  private static JsonObject sendManifest(Socket socket, Fixture fixture, String service)
      throws IOException {
    TestWebSocketClient.sendText(
        socket,
        "{\"type\":\"manifest\",\"service\":\""
            + service
            + "\",\"tunnelOwner\":\"supervised\",\"prefer\":[\"cloudflare-quick\"],"
            + "\"constraints\":{},\"upstream\":\"http://127.0.0.1:7681\"}");
    return readJson(socket);
  }

  private static void sendRegister(Socket socket, String endpoint) throws IOException {
    TestWebSocketClient.sendText(
        socket,
        "{\"type\":\"register\",\"service\":\""
            + SERVICE
            + "\",\"provider\":\"cloudflare-quick\",\"endpoint\":\""
            + endpoint
            + "\",\"expiresAt\":"
            + EXPIRES_AT
            + ",\"candidates\":[]}");
  }

  private static void sendHeartbeat(Socket socket, long generation, String health)
      throws IOException {
    TestWebSocketClient.sendText(
        socket,
        "{\"type\":\"heartbeat\",\"service\":\""
            + SERVICE
            + "\",\"generation\":"
            + generation
            + ",\"health\":\""
            + health
            + "\"}");
  }

  private static int resolve(RouterHandler router, GadgetToken ignored) throws Exception {
    Response response =
        router.handle(new Request("GET", "/_resolve/" + SERVICE, Map.of(), new byte[0]));
    return response.status();
  }

  private static JsonObject readJson(Socket socket) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
    assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
    return JsonObject.parse(new String(frame.payload(), StandardCharsets.UTF_8));
  }

  private static Fixture fixture(Path databaseFile) throws IOException {
    return new Fixture(databaseFile);
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final GadgetToken token = GadgetToken.generate();
    final AtomicLong now = new AtomicLong(NOW);
    final RouterHandler router;

    Fixture(Path databaseFile) throws IOException {
      Files.createDirectories(databaseFile.getParent());
      database = new SqliteCliDatabase(databaseFile);
      for (String statement : RegistrySchema.CREATE_STATEMENTS) {
        database.execute(statement, List.of());
      }
      new SqliteGadgetDao(database)
          .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(token.tokenHash())));
      TunnelProviderRegistry registry = new TunnelProviderRegistry();
      registry.register(new CloudflaredRunner());
      router =
          new RouterHandler(
              database,
              token.token()::equals,
              registry,
              new WebhookDelivery(),
              now::get,
              LEASE_MILLIS);
    }

    HttpServer server() throws IOException {
      HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, router);
      server.start();
      return server;
    }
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

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
