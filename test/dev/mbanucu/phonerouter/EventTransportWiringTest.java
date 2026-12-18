package dev.mbanucu.phonerouter;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.events.BuiltInEventTransports;
import dev.mbanucu.phonerouter.core.events.EventTransport;
import dev.mbanucu.phonerouter.core.events.EventTransportKind;
import dev.mbanucu.phonerouter.core.events.EventTransportRegistry;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/** Wiring test: RouterService installs the built-in event transport registry in production. */
public final class EventTransportWiringTest {
  private static final String DIRECTORY_TOKEN = "directory-secret";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-event-transport-wiring-test");
    try {
      routerServiceWiresBuiltInEventTransports();
      routerHandlerExposesBuiltInRegistry(directory.resolve("wiring.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS EventTransportWiringTest");
  }

  private static void routerServiceWiresBuiltInEventTransports() throws IOException {
    String service =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));
    assertContains(service, "BuiltInEventTransports.registry()");
    assertContains(service, "new RouterHandler(");
    assertContains(service, "eventTransports");
  }

  private static void routerHandlerExposesBuiltInRegistry(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    EventTransportRegistry registry = BuiltInEventTransports.registry();
    RouterHandler router =
        new RouterHandler(
            database,
            DIRECTORY_TOKEN::equals,
            new TunnelProviderRegistry(),
            new SessionStore(),
            registry);

    assertEquals(
        List.of(
            EventTransportKind.PULL,
            EventTransportKind.SSE,
            EventTransportKind.WEBHOOK,
            EventTransportKind.WSS),
        router.eventTransports().transports().stream().map(EventTransport::kind).toList());
    assertTrue(
        router.eventTransports().capabilityTable().contains("| wss | yes | yes | yes |"),
        "wired registry renders the built-in transport capabilities");
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertContains(String actual, String expectedPart) {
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
