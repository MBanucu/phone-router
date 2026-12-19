package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.agent.OnDemandLeaseResponse;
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
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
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
import java.util.concurrent.atomic.AtomicReference;

/** Wiring test: GET /_resolve/<published-name> relays a lease request over /_agent. */
public final class OnDemandLeaseWiringTest {
  private static final String GADGET = "laptop-agent";
  private static final String TOKEN = "ondemand-wiring-token";
  private static final long EXPIRES_AT = System.currentTimeMillis() + 60_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-ondemand-wiring-test");
    try {
      resolvesThroughLiveAgentSocketWithoutStoringEndpoint(directory.resolve("wiring.db"));
      failsClosedWhenPublisherIsOffline(directory.resolve("offline.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS OnDemandLeaseWiringTest");
  }

  private static void resolvesThroughLiveAgentSocketWithoutStoringEndpoint(Path databaseFile)
      throws Exception {
    SqliteCliDatabase database = openDatabase(databaseFile);
    RouterHandler handler = new RouterHandler(database);
    new SqliteGadgetDao(database)
        .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    long now = System.currentTimeMillis();
    new SqlitePublishedNameDao(database)
        .register("site.dir", "127.0.0.1:8080", GADGET, 1, now + 120_000L, now);
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler);
    server.start();
    try (Socket socket = TestWebSocketClient.upgradedSocket(server, "/_agent", TOKEN)) {
      sendManifest(socket);
      Frame admission = TestWebSocketClient.readFrame(socket.getInputStream());
      assertEquals(TestWebSocketClient.OPCODE_TEXT, admission.opcode());
      assertTrue(
          admissionText(admission).contains("\"admitted\":true"), "manifest was not admitted");

      AtomicReference<Response> firstResponse = new AtomicReference<>();
      AtomicReference<Throwable> firstError = new AtomicReference<>();
      Thread first = resolveInBackground(handler, firstResponse, firstError);
      JsonObject firstRequest = readLeaseRequest(socket);
      String firstRequestId = firstRequest.requireString("requestId");
      assertEquals("site.dir", firstRequest.requireString("service"));
      TestWebSocketClient.sendText(
          socket,
          new OnDemandLeaseResponse(
                  firstRequestId,
                  "site.dir",
                  TunnelProvider.CLOUDFLARE_QUICK,
                  "https://one.example",
                  3,
                  EXPIRES_AT)
              .toJson());
      first.join(3_000L);
      assertTrue(!first.isAlive(), "first resolve did not finish");
      assertTrue(firstError.get() == null, "first resolve failed: " + firstError.get());
      Response response = firstResponse.get();
      assertEquals(200, response.status());
      JsonObject firstJson = JsonObject.parse(text(response));
      assertEquals("site.dir", firstJson.requireString("service"));
      assertEquals("cloudflare-quick", firstJson.requireString("provider"));
      assertEquals("https://one.example", firstJson.requireString("endpoint"));
      assertEquals(3L, firstJson.requireLong("generation"));
      assertEquals(EXPIRES_AT, firstJson.requireLong("expiresAt"));
      assertEquals("healthy", firstJson.requireString("health"));
      assertTrue(firstJson.requireLong("issuedAt") > 0L, "issuedAt must be positive");
      SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
      assertEquals(Optional.empty(), endpoints.findByService("site.dir"));

      AtomicReference<Response> secondResponse = new AtomicReference<>();
      AtomicReference<Throwable> secondError = new AtomicReference<>();
      Thread second = resolveInBackground(handler, secondResponse, secondError);
      JsonObject secondRequest = readLeaseRequest(socket);
      String secondRequestId = secondRequest.requireString("requestId");
      assertTrue(
          !firstRequestId.equals(secondRequestId), "each resolve must request a fresh lease");
      TestWebSocketClient.sendText(
          socket,
          new OnDemandLeaseResponse(
                  secondRequestId,
                  "site.dir",
                  TunnelProvider.PINGGY,
                  "https://two.example",
                  4,
                  EXPIRES_AT)
              .toJson());
      second.join(3_000L);
      assertTrue(!second.isAlive(), "second resolve did not finish");
      assertTrue(secondError.get() == null, "second resolve failed: " + secondError.get());
      assertEquals(200, secondResponse.get().status());
      assertTrue(
          text(secondResponse.get()).contains("\"endpoint\":\"https://two.example\""),
          "second resolve should relay fresh publisher endpoint");
      assertEquals(Optional.empty(), endpoints.findByService("site.dir"));
      handler.tick(now);
      assertEquals(Optional.empty(), endpoints.findByService("site.dir"));
      TestWebSocketClient.sendClose(socket);
    } finally {
      server.close();
    }
  }

  private static void failsClosedWhenPublisherIsOffline(Path databaseFile) throws Exception {
    SqliteCliDatabase database = openDatabase(databaseFile);
    RouterHandler handler = new RouterHandler(database);
    long now = System.currentTimeMillis();
    new SqlitePublishedNameDao(database)
        .register("site.dir", "127.0.0.1:8080", GADGET, 1, now + 120_000L, now);

    Response response =
        handler.handle(new Request("GET", "/_resolve/site.dir", Map.of(), new byte[0]));

    assertEquals(404, response.status());
    assertEquals("Not Found", text(response));
    assertEquals(Optional.empty(), new SqliteEndpointDao(database).findByService("site.dir"));
  }

  private static Thread resolveInBackground(
      RouterHandler handler, AtomicReference<Response> response, AtomicReference<Throwable> error) {
    Thread thread =
        new Thread(() -> {
          try {
            response.set(
                handler.handle(new Request("GET", "/_resolve/site.dir", Map.of(), new byte[0])));
          } catch (Throwable failure) {
            error.set(failure);
          }
        });
    thread.start();
    return thread;
  }

  private static JsonObject readLeaseRequest(Socket socket) throws IOException {
    Frame frame = TestWebSocketClient.readFrame(socket.getInputStream());
    assertEquals(TestWebSocketClient.OPCODE_TEXT, frame.opcode());
    String text = new String(frame.payload(), StandardCharsets.UTF_8);
    JsonObject object = JsonObject.parse(text);
    assertEquals("lease.request", object.requireString("type"));
    return object;
  }

  private static void sendManifest(Socket socket) throws IOException {
    TestWebSocketClient.sendText(
        socket,
        "{\"type\":\"manifest\",\"service\":\"site.dir\",\"tunnelOwner\":\"supervised\","
            + "\"prefer\":[\"cloudflare-quick\"],\"constraints\":{},"
            + "\"upstream\":\"http://127.0.0.1:8080\"}");
  }

  private static String admissionText(Frame frame) {
    return new String(frame.payload(), StandardCharsets.UTF_8);
  }

  private static SqliteCliDatabase openDatabase(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return database;
  }

  private static String text(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
