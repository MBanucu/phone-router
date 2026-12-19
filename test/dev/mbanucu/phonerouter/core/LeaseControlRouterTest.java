package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.agent.AgentManifest;
import dev.mbanucu.phonerouter.core.lease.LeaseState;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** JVM tests for RouterHandler wiring of the directory-owned lease controller. */
public final class LeaseControlRouterTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-lease-router-test");
    try {
      routerAdmitAndShutdownReachLeaseController(directory.resolve("lease.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS LeaseControlRouterTest");
  }

  private static void routerAdmitAndShutdownReachLeaseController(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    RouterHandler router = new RouterHandler(database);
    AgentManifest manifest =
        new AgentManifest(
            "herdr", TunnelOwner.SUPERVISED, List.of(), Map.of(), "http://127.0.0.1:7681");

    router.agents().admit("laptop-agent", manifest);
    assertEquals(
        LeaseState.STARTED, router.agents().leaseController().lease("herdr").orElseThrow().state());

    long expiresAt =
        router.agents().leaseController().lease("herdr").orElseThrow().leaseExpiresAt();
    router.tick(expiresAt);
    assertEquals(
        LeaseState.RETIRED, router.agents().leaseController().lease("herdr").orElseThrow().state());
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
