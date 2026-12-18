package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.handover.SubscriberKind;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JVM tests: RouterHandler exposes the shared gadget token service and revocation closes live
 * sessions.
 */
public final class GadgetTokensHandlerTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-gadget-tokens-handler-test");
    try {
      handlerExposesSharedServiceAndRevokeClosesOwnedSubscription(directory.resolve("wire.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS GadgetTokensHandlerTest");
  }

  private static void handlerExposesSharedServiceAndRevokeClosesOwnedSubscription(
      Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    EventHub hub = new EventHub();
    RouterHandler handler =
        new RouterHandler(
            database,
            new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime),
            token -> false,
            hub);
    IssuedGadgetToken issued = handler.gadgetTokens().issue("laptop-agent", Provider.NIXOS);
    AtomicBoolean closed = new AtomicBoolean();
    EventHub.Subscription subscription =
        hub.subscribe(
            Set.of("herdr"),
            SubscriberKind.ACK_CAPABLE,
            json -> {},
            GadgetToken.hash(issued.token()),
            () -> closed.set(true));

    Optional<Gadget> revoked = handler.gadgetTokens().revoke("laptop-agent");

    assertEquals(true, revoked.isPresent());
    assertEquals(true, closed.get());
    assertEquals(true, subscription.isClosed());
    assertEquals(
        Optional.empty(),
        new SqliteGadgetDao(database).findByName("laptop-agent").orElseThrow().tokenHash());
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
