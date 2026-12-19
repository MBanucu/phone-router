package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for persisted directory-name declarations with ownership and generation fencing. */
public final class SqlitePublishedNameDaoTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES = NOW + 60_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-published-name-dao-test");
    try {
      registersRenewsAndDeletesOwnedName(directory.resolve("lifecycle.db"));
      rejectsForeignOwnershipAndStaleGeneration(directory.resolve("fencing.db"));
      expiresStaleDeclarationsAndReleasesOwnership(directory.resolve("expiry.db"));
      listsAllPublishedNames(directory.resolve("list.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS SqlitePublishedNameDaoTest");
  }

  private static void registersRenewsAndDeletesOwnedName(Path databaseFile) {
    SqlitePublishedNameDao names = dao(databaseFile);

    PublishedName stored =
        names.register("site.dir", "127.0.0.1:8080", "laptop-agent", 1L, EXPIRES, NOW);

    assertEquals("site.dir", stored.name());
    assertEquals("127.0.0.1:8080", stored.origin());
    assertEquals("laptop-agent", stored.gadget());
    assertEquals(1L, stored.generation());
    assertEquals(EXPIRES, stored.expiresAt());
    assertEquals(NOW, stored.updatedAt());
    assertEquals(Optional.of(stored), names.findByName("site.dir"));

    long renewedExpiry = EXPIRES + 60_000L;
    Optional<PublishedName> renewed =
        names.renew("site.dir", "laptop-agent", 1L, renewedExpiry, NOW + 10_000L);
    assertEquals(true, renewed.isPresent());
    assertEquals(renewedExpiry, renewed.orElseThrow().expiresAt());
    assertEquals(NOW + 10_000L, renewed.orElseThrow().updatedAt());

    assertEquals(true, names.delete("site.dir", "laptop-agent", 1L));
    assertEquals(Optional.empty(), names.findByName("site.dir"));
  }

  private static void rejectsForeignOwnershipAndStaleGeneration(Path databaseFile) {
    SqlitePublishedNameDao names = dao(databaseFile);
    names.register("site.dir", "127.0.0.1:8080", "laptop-agent", 2L, EXPIRES, NOW);

    assertThrows(
        OwnershipConflictException.class,
        () -> names.register("site.dir", "127.0.0.1:9090", "other-agent", 3L, EXPIRES, NOW));
    assertThrows(
        StaleGenerationException.class,
        () -> names.register("site.dir", "127.0.0.1:9090", "laptop-agent", 1L, EXPIRES, NOW));
    assertThrows(
        IllegalArgumentException.class,
        () -> names.register("site.dir", "127.0.0.1:9090", "laptop-agent", 2L, EXPIRES, NOW));
    assertEquals(false, names.delete("site.dir", "other-agent", 2L));
    assertEquals(false, names.delete("site.dir", "laptop-agent", 1L));
    assertEquals(Optional.empty(), names.renew("site.dir", "other-agent", 2L, EXPIRES, NOW));
    assertEquals(Optional.empty(), names.renew("site.dir", "laptop-agent", 1L, EXPIRES, NOW));
    assertEquals(
        Optional.of("127.0.0.1:8080"), names.findByName("site.dir").map(PublishedName::origin));
  }

  private static void expiresStaleDeclarationsAndReleasesOwnership(Path databaseFile) {
    SqlitePublishedNameDao names = dao(databaseFile);
    names.register("site.dir", "127.0.0.1:8080", "laptop-agent", 1L, EXPIRES, NOW);
    names.register("other.dir", "127.0.0.1:8081", "laptop-agent", 1L, EXPIRES, NOW);

    assertEquals(0, names.deleteExpired(NOW));
    assertEquals(
        Optional.empty(), names.renew("site.dir", "laptop-agent", 1L, EXPIRES + 10_000L, EXPIRES));
    assertEquals(2, names.deleteExpired(EXPIRES));
    assertEquals(Optional.empty(), names.findByName("site.dir"));
    assertEquals(Optional.empty(), names.findByName("other.dir"));

    PublishedName reclaimed =
        names.register("site.dir", "127.0.0.1:9090", "other-agent", 1L, EXPIRES + 60_000L, EXPIRES);
    assertEquals("other-agent", reclaimed.gadget());
    assertEquals("127.0.0.1:9090", reclaimed.origin());
  }

  private static void listsAllPublishedNames(Path databaseFile) {
    SqlitePublishedNameDao names = dao(databaseFile);
    assertEquals(List.of(), names.findAll());
    names.register("zeta.dir", "127.0.0.1:8081", "laptop-agent", 1L, EXPIRES, NOW);
    names.register("site.dir", "127.0.0.1:8080", "laptop-agent", 1L, EXPIRES, NOW);

    List<PublishedName> all = names.findAll();

    assertEquals(List.of("site.dir", "zeta.dir"), all.stream().map(PublishedName::name).toList());
    assertEquals("127.0.0.1:8080", all.get(0).origin());
    assertEquals("127.0.0.1:8081", all.get(1).origin());
  }

  private static SqlitePublishedNameDao dao(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return new SqlitePublishedNameDao(database);
  }

  private static void assertThrows(Class<? extends RuntimeException> type, Runnable action) {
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
