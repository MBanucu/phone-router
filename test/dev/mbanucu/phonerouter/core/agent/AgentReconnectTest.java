package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM tests for forcing agent control-plane reconnects after network changes. */
public final class AgentReconnectTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-agent-reconnect-test");
    try {
      disconnectAllClosesEverySocketAndRemovesSinks(directory.resolve("all.db"));
      closingAConnectionNormallyDoesNotInvokeReconnect(directory.resolve("close.db"));
      reconnectCallbackFailureDoesNotBlockOtherAgents(directory.resolve("errors.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AgentReconnectTest");
  }

  private static void disconnectAllClosesEverySocketAndRemovesSinks(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    AtomicInteger firstClosed = new AtomicInteger();
    AtomicInteger secondClosed = new AtomicInteger();
    fixture.channel.connect("agent-a", json -> {}, firstClosed::incrementAndGet);
    fixture.channel.connect("agent-b", json -> {}, secondClosed::incrementAndGet);
    fixture.channel.connect("agent-c", json -> {});

    assertEquals(3, fixture.service.requestControlPlaneReconnect());

    assertEquals(1, firstClosed.get());
    assertEquals(1, secondClosed.get());
    assertTrue(!fixture.channel.isConnected("agent-a"), "agent-a sink removed");
    assertTrue(!fixture.channel.isConnected("agent-b"), "agent-b sink removed");
    assertTrue(!fixture.channel.isConnected("agent-c"), "agent-c sink removed");
    assertEquals(0, fixture.service.requestControlPlaneReconnect());
    assertEquals(1, firstClosed.get());
  }

  private static void closingAConnectionNormallyDoesNotInvokeReconnect(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    AtomicInteger closed = new AtomicInteger();
    AgentCommandChannel.Connection connection =
        fixture.channel.connect("agent-a", json -> {}, closed::incrementAndGet);

    connection.close();
    assertEquals(0, fixture.service.requestControlPlaneReconnect());

    assertEquals(0, closed.get());
    assertTrue(!fixture.channel.isConnected("agent-a"), "closed connection removed");
  }

  private static void reconnectCallbackFailureDoesNotBlockOtherAgents(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    AtomicInteger secondClosed = new AtomicInteger();
    fixture.channel.connect(
        "agent-a",
        json -> {
          throw new AssertionError("sink is not called on reconnect");
        },
        () -> {
          throw new IllegalStateException("socket already broken");
        });
    fixture.channel.connect("agent-b", json -> {}, secondClosed::incrementAndGet);

    assertEquals(2, fixture.service.requestControlPlaneReconnect());

    assertEquals(1, secondClosed.get());
    assertTrue(!fixture.channel.isConnected("agent-a"), "broken agent removed");
    assertTrue(!fixture.channel.isConnected("agent-b"), "healthy agent removed");
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    AgentCommandChannel channel = new AgentCommandChannel(endpoints);
    AgentService service = new AgentService(endpoints, channel, () -> 1_000L, 60_000L);
    return new Fixture(channel, service);
  }

  private static final class Fixture {
    final AgentCommandChannel channel;
    final AgentService service;

    Fixture(AgentCommandChannel channel, AgentService service) {
      this.channel = channel;
      this.service = service;
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(int expected, int actual) {
    if (expected != actual) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
