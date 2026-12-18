package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/** JVM tests for the Android-free paginated audit viewer and redacted export. */
public final class AuditLogViewModelTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-audit-view-model-test");
    try {
      emptyLogShowsEmptyStateAndNoNavigation(directory.resolve("empty.db"));
      pagesForwardAndBackWithHasNextHasPrevious(directory.resolve("pages.db"));
      rendersEntryFieldsAndOptionalReason(directory.resolve("render.db"));
      refreshReloadsCurrentPage(directory.resolve("refresh.db"));
      exportIncludesAllPagesWithRedactedSecretsAndPrivateAddresses(
          directory.resolve("export.db"));
      rejectsInvalidPageSize();
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AuditLogViewModelTest");
  }

  private static void emptyLogShowsEmptyStateAndNoNavigation(Path databaseFile) {
    AuditLogViewModel viewModel = new AuditLogViewModel(openDao(databaseFile), 2);

    assertEquals("No audit entries yet", viewModel.view());
    assertEquals(List.of(), viewModel.entries());
    assertEquals(1, viewModel.pageNumber());
    assertEquals(false, viewModel.hasPrevious());
    assertEquals(false, viewModel.hasNext());
    assertEquals(false, viewModel.previousPage());
    assertEquals(false, viewModel.nextPage());
  }

  private static void pagesForwardAndBackWithHasNextHasPrevious(Path databaseFile) {
    SqliteAuditDao dao = openDao(databaseFile);
    for (long index = 1; index <= 5; index++) {
      dao.record(
          new AuditEntry(index * 1000L, AuditAction.RESOLVE, "herdr", "phone", index));
    }
    AuditLogViewModel viewModel = new AuditLogViewModel(dao, 2);

    assertEquals(List.of(1L, 2L), generations(viewModel));
    assertEquals(1, viewModel.pageNumber());
    assertEquals(false, viewModel.hasPrevious());
    assertEquals(true, viewModel.hasNext());

    assertEquals(true, viewModel.nextPage());
    assertEquals(List.of(3L, 4L), generations(viewModel));
    assertEquals(2, viewModel.pageNumber());
    assertEquals(true, viewModel.hasPrevious());
    assertEquals(true, viewModel.hasNext());

    assertEquals(true, viewModel.nextPage());
    assertEquals(List.of(5L), generations(viewModel));
    assertEquals(3, viewModel.pageNumber());
    assertEquals(false, viewModel.hasNext());

    assertEquals(false, viewModel.nextPage());
    assertEquals(3, viewModel.pageNumber());
    assertEquals(true, viewModel.previousPage());
    assertEquals(List.of(3L, 4L), generations(viewModel));
    assertEquals(true, viewModel.previousPage());
    assertEquals(List.of(1L, 2L), generations(viewModel));
    assertEquals(false, viewModel.previousPage());
    assertEquals(1, viewModel.pageNumber());
  }

  private static void rendersEntryFieldsAndOptionalReason(Path databaseFile) {
    SqliteAuditDao dao = openDao(databaseFile);
    dao.record(
        new AuditEntry(
            1_700_000_000_000L,
            AuditAction.SELECT_PROVIDER,
            "herdr",
            "phone",
            3L,
            "selected pinggy"));
    dao.record(new AuditEntry(1_700_000_001_000L, AuditAction.RESOLVE, "docs", "laptop", 1L));
    AuditLogViewModel viewModel = new AuditLogViewModel(dao, 10);

    String text = viewModel.view();

    assertContains(
        String.join(
            "\n",
            "time: 2023-11-14T22:13:20Z",
            "action: select-provider",
            "service: herdr",
            "actor: phone",
            "generation: 3",
            "reason: selected pinggy"),
        text);
    assertContains(
        String.join(
            "\n",
            "time: 2023-11-14T22:13:21Z",
            "action: resolve",
            "service: docs",
            "actor: laptop",
            "generation: 1"),
        text);
  }

  private static void refreshReloadsCurrentPage(Path databaseFile) {
    SqliteAuditDao dao = openDao(databaseFile);
    dao.record(new AuditEntry(1_000L, AuditAction.REGISTER, "herdr", "phone", 1L));
    AuditLogViewModel viewModel = new AuditLogViewModel(dao, 10);
    assertEquals(1, viewModel.entries().size());

    dao.record(new AuditEntry(2_000L, AuditAction.WITHDRAW, "docs", "phone", 1L));
    viewModel.refresh();

    assertEquals(2, viewModel.entries().size());
    assertContains("withdraw", viewModel.view());
  }

  private static void exportIncludesAllPagesWithRedactedSecretsAndPrivateAddresses(
      Path databaseFile) {
    SqliteAuditDao dao = openDao(databaseFile);
    String longHash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    dao.record(
        new AuditEntry(
            1_000L,
            AuditAction.RESOLVE,
            "herdr",
            "10.0.0.2",
            1L,
            "Bearer super-secret-token token=abc123 hash "
                + longHash
                + " at 192.168.1.5:8787 http://192.168.1.5:8787/private"));
    dao.record(
        new AuditEntry(
            2_000L,
            AuditAction.REDIRECT,
            "docs",
            "127.0.0.1",
            2L,
            "from localhost and laptop.local and fd00::1"));
    dao.record(
        new AuditEntry(
            3_000L,
            AuditAction.REGISTER,
            "site",
            "laptop-agent",
            3L,
            "selected pinggy; skipped serveo (quota exhausted)"));
    AuditLogViewModel viewModel = new AuditLogViewModel(dao, 1);
    assertEquals(1, viewModel.entries().size());

    String exported = viewModel.exportText();

    assertEquals(3, exported.split("\n").length);
    assertNotContains(exported, "10.0.0.2");
    assertNotContains(exported, "192.168.1.5");
    assertNotContains(exported, "127.0.0.1");
    assertNotContains(exported, "localhost");
    assertNotContains(exported, "laptop.local");
    assertNotContains(exported, "fd00::1");
    assertNotContains(exported, "super-secret-token");
    assertNotContains(exported, "abc123");
    assertNotContains(exported, longHash);
    assertContains("[redacted-private-address]", exported);
    assertContains("[redacted-secret]", exported);
    assertContains("laptop-agent", exported);
    assertContains("selected pinggy; skipped serveo (quota exhausted)", exported);
  }

  private static void rejectsInvalidPageSize() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new AuditLogViewModel(null, 0));
  }

  private static List<Long> generations(AuditLogViewModel viewModel) {
    return viewModel.entries().stream().map(AuditEntry::generation).toList();
  }

  private static SqliteAuditDao openDao(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return new SqliteAuditDao(database);
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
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

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
