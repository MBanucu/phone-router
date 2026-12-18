package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import java.util.List;

/** JVM tests for filtering and rendering one gadget's audit entries. */
public final class GadgetAuditEntriesTest {
  public static void main(String[] args) {
    filtersTokenAndOwnedServiceEntriesWithoutSecrets();
    rejectsInvalidInput();
    System.out.println("PASS GadgetAuditEntriesTest");
  }

  private static void filtersTokenAndOwnedServiceEntriesWithoutSecrets() {
    List<AuditEntry> entries =
        List.of(
            entry(100L, AuditAction.CREATE_GADGET, "phone-herdr", "ui", "gadget token created"),
            entry(200L, AuditAction.REGISTER, "herdr", "phone-herdr", ""),
            entry(300L, AuditAction.REGISTER, "files", "other-agent", ""),
            entry(400L, AuditAction.REVOKE, "phone-herdr", "adb", ""));

    List<AuditEntry> filtered = GadgetAuditEntries.filter(entries, "phone-herdr", List.of("herdr"));

    assertEquals(3, filtered.size());
    String rendered = GadgetAuditEntries.render(filtered);
    assertContains("revoke", rendered);
    assertContains("register", rendered);
    assertContains("create-gadget", rendered);
    assertContains("herdr", rendered);
    assertContains("phone-herdr", rendered);
    assertNotContains("files", rendered);
    if (!(rendered.indexOf("revoke") < rendered.indexOf("create-gadget"))) {
      throw new AssertionError("rendered audit entries must show the newest first");
    }
    assertEquals("No audit entries for this gadget", GadgetAuditEntries.render(List.of()));
  }

  private static void rejectsInvalidInput() {
    assertThrows(
        NullPointerException.class,
        () -> GadgetAuditEntries.filter(null, "phone-herdr", List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> GadgetAuditEntries.filter(List.of(), " ", List.of()));
    assertThrows(
        NullPointerException.class,
        () -> GadgetAuditEntries.filter(List.of(), "phone-herdr", null));
    assertThrows(NullPointerException.class, () -> GadgetAuditEntries.render(null));
  }

  private static AuditEntry entry(
      long occurredAt, AuditAction action, String service, String actor, String reason) {
    return new AuditEntry(occurredAt, action, service, actor, 0L, reason);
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
