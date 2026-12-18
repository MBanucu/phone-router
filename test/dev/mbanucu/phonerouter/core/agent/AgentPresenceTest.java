package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for live agent activity tracking used by Gadgets presence. */
public final class AgentPresenceTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-agent-presence-test");
    try {
      recordsConnectionAndProtocolActivityWithClock(directory.resolve("presence.db"));
      rejectsBlankGadgetNames();
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AgentPresenceTest");
  }

  private static void recordsConnectionAndProtocolActivityWithClock(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    AtomicLong now = new AtomicLong(1_000L);
    AgentService service = new AgentService(new SqliteEndpointDao(database), now::get, 60_000L);

    assertEquals(OptionalLong.empty(), service.lastSeen("laptop-agent"));
    assertEquals(false, service.isConnected("laptop-agent"));

    service.recordActivity("laptop-agent");
    assertEquals(OptionalLong.of(1_000L), service.lastSeen("laptop-agent"));

    now.set(2_500L);
    service.recordActivity("laptop-agent");
    assertEquals(OptionalLong.of(2_500L), service.lastSeen("laptop-agent"));

    AgentSession session = new AgentSession("laptop-agent", service);
    now.set(4_000L);
    try {
      session.handle("{\"type\":\"mystery\"}");
      throw new AssertionError("unknown message type must fail");
    } catch (IllegalArgumentException expected) {
      assertEquals(true, expected.getMessage().contains("mystery"));
    }
    assertEquals(OptionalLong.of(4_000L), service.lastSeen("laptop-agent"));
    assertEquals(OptionalLong.empty(), service.lastSeen("other-agent"));
  }

  private static void rejectsBlankGadgetNames() {
    SqliteCliDatabase database = openDatabase(Path.of(":memory:"));
    AgentService service = new AgentService(new SqliteEndpointDao(database), () -> 1_000L, 60_000L);
    assertThrows(IllegalArgumentException.class, () -> service.recordActivity(" "));
    assertThrows(IllegalArgumentException.class, () -> service.recordActivity(null));
    assertThrows(IllegalArgumentException.class, () -> service.lastSeen(" "));
    assertThrows(IllegalArgumentException.class, () -> service.lastSeen(null));
  }

  private static SqliteCliDatabase openDatabase(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return database;
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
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
}
