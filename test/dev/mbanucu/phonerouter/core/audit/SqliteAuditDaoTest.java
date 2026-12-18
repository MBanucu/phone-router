package dev.mbanucu.phonerouter.core.audit;

import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** JVM tests for the SQLite audit log DAO, run against the sqlite3 CLI. */
public final class SqliteAuditDaoTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-audit-dao-test");
    try {
      recordAndFindEntry(directory);
      findAllReturnsEntriesInAppendOrder(directory);
      entryRejectsInvalidFields();
      jsonUsesCamelCaseFieldsAndWireAction();
      reasonRoundTripsAndAppearsInJson(directory);
      findLatestReturnsNewestMatchingActionAndService(directory.resolve("latest.db"));
      actionParsesWireValues();
      capsRetainedAuditEntries(directory.resolve("cap.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS SqliteAuditDaoTest");
  }

  private static void recordAndFindEntry(Path directory) {
    SqliteAuditDao dao = openDao(directory.resolve("record.db"));
    AuditEntry entry =
        new AuditEntry(1_800_000_000_000L, AuditAction.REDIRECT, "herdr", "192.0.2.10", 3L);

    dao.record(entry);

    assertEquals(List.of(entry), dao.findAll());
  }

  private static void findAllReturnsEntriesInAppendOrder(Path directory) {
    SqliteAuditDao dao = openDao(directory.resolve("order.db"));
    AuditEntry first = new AuditEntry(20L, AuditAction.REGISTER, "herdr", "laptop", 1L);
    AuditEntry second = new AuditEntry(10L, AuditAction.RESOLVE, "herdr", "phone", 2L);

    dao.record(first);
    dao.record(second);

    assertEquals(List.of(first, second), dao.findAll());
  }

  private static void entryRejectsInvalidFields() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuditEntry(-1L, AuditAction.RESOLVE, "herdr", "phone", 1L));
    assertThrows(
        IllegalArgumentException.class, () -> new AuditEntry(1L, null, "herdr", "phone", 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuditEntry(1L, AuditAction.RESOLVE, " ", "phone", 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuditEntry(1L, AuditAction.RESOLVE, "herdr", "", 1L));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuditEntry(1L, AuditAction.RESOLVE, "herdr", "phone", -1L));
  }

  private static void jsonUsesCamelCaseFieldsAndWireAction() {
    AuditEntry entry =
        new AuditEntry(1_700_000_000_000L, AuditAction.RESOLVE, "herdr", "10.0.0.2", 2L);

    assertEquals(
        "{\"occurredAt\":1700000000000,\"action\":\"resolve\",\"service\":\"herdr\","
            + "\"actor\":\"10.0.0.2\",\"generation\":2}",
        entry.toJson());
  }

  private static void reasonRoundTripsAndAppearsInJson(Path directory) {
    SqliteAuditDao dao = openDao(directory.resolve("reason.db"));
    AuditEntry entry =
        new AuditEntry(
            1_700_000_000_000L,
            AuditAction.SELECT_PROVIDER,
            "herdr",
            "phone",
            0L,
            "selected pinggy; skipped serveo (quota exhausted)");

    dao.record(entry);

    assertEquals(List.of(entry), dao.findAll());
    assertEquals(
        "{\"occurredAt\":1700000000000,\"action\":\"select-provider\",\"service\":\"herdr\","
            + "\"actor\":\"phone\",\"generation\":0,"
            + "\"reason\":\"selected pinggy; skipped serveo (quota exhausted)\"}",
        entry.toJson());
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuditEntry(1L, AuditAction.RESOLVE, "herdr", "phone", 1L, null));
  }

  private static void findLatestReturnsNewestMatchingActionAndService(Path databaseFile) {
    SqliteAuditDao dao = openDao(databaseFile);
    AuditEntry first =
        new AuditEntry(100L, AuditAction.CREATE_GADGET, "laptop-agent", "ui", 0L, "created");
    AuditEntry other =
        new AuditEntry(200L, AuditAction.CREATE_GADGET, "phone-agent", "adb", 0L, "created");
    AuditEntry newest =
        new AuditEntry(300L, AuditAction.CREATE_GADGET, "laptop-agent", "adb", 0L, "reissued");
    dao.record(first);
    dao.record(other);
    dao.record(newest);

    assertEquals(Optional.of(newest), dao.findLatest(AuditAction.CREATE_GADGET, "laptop-agent"));
    assertEquals(Optional.empty(), dao.findLatest(AuditAction.REVOKE, "laptop-agent"));
    assertEquals(Optional.empty(), dao.findLatest(AuditAction.CREATE_GADGET, "missing-agent"));
    assertThrows(NullPointerException.class, () -> dao.findLatest(null, "laptop-agent"));
    assertThrows(
        IllegalArgumentException.class, () -> dao.findLatest(AuditAction.CREATE_GADGET, " "));
  }

  private static void actionParsesWireValues() {
    assertEquals(AuditAction.RESOLVE, AuditAction.fromWire("resolve"));
    assertEquals(AuditAction.REDIRECT, AuditAction.fromWire("redirect"));
    assertEquals(AuditAction.REGISTER, AuditAction.fromWire("register"));
    assertEquals(AuditAction.SELECT_PROVIDER, AuditAction.fromWire("select-provider"));
    assertThrows(IllegalArgumentException.class, () -> AuditAction.fromWire("bogus"));
  }

  private static void capsRetainedAuditEntries(Path databaseFile) {
    SqliteCliDatabase database = openDatabase(databaseFile);
    SqliteAuditDao dao = new SqliteAuditDao(database);
    int total = 1001;
    database.transaction(() -> {
      for (int index = 1; index <= total; index++) {
        dao.record(new AuditEntry(index, AuditAction.RESOLVE, "herdr", "actor", index));
      }
      return null;
    });

    List<AuditEntry> retained = dao.findAll();

    assertEquals(1000, retained.size());
    assertEquals(2L, retained.get(0).generation());
    assertEquals((long) total, retained.get(retained.size() - 1).generation());
  }

  private static SqliteAuditDao openDao(Path databaseFile) {
    return new SqliteAuditDao(openDatabase(databaseFile));
  }

  private static SqliteCliDatabase openDatabase(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return database;
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
