package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import java.util.List;

/** JVM tests for filtering and rendering audit entries related to one provider. */
public final class ProviderAuditEntriesTest {
  public static void main(String[] args) {
    filtersByRelatedServiceOrProviderDecisionReason();
    rejectsInvalidInput();
    System.out.println("PASS ProviderAuditEntriesTest");
  }

  private static void filtersByRelatedServiceOrProviderDecisionReason() {
    List<AuditEntry> entries =
        List.of(
            entry(100L, AuditAction.REGISTER, "herdr", "phone", ""),
            entry(200L, AuditAction.SELECT_PROVIDER, "docs", "phone", "selected pinggy"),
            entry(300L, AuditAction.CREATE_GADGET, "phone-herdr", "ui", ""),
            entry(400L, AuditAction.ROTATE_ROUTE, "mail", "adb", "managed"));

    List<AuditEntry> filtered =
        ProviderAuditEntries.filter(entries, "pinggy", List.of("herdr", "mail"));

    assertEquals(3, filtered.size());
    String rendered = ProviderAuditEntries.render(filtered);
    assertContains("rotate-route", rendered);
    assertContains("select-provider", rendered);
    assertContains("register", rendered);
    assertContains("actor: adb", rendered);
    assertNotContains("create-gadget", rendered);
    if (!(rendered.indexOf("rotate-route") < rendered.indexOf("select-provider"))) {
      throw new AssertionError("rendered audit entries must show the newest first");
    }
    assertEquals("No audit entries for this provider", ProviderAuditEntries.render(List.of()));
  }

  private static void rejectsInvalidInput() {
    assertThrows(
        NullPointerException.class, () -> ProviderAuditEntries.filter(null, "pinggy", List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> ProviderAuditEntries.filter(List.of(), " ", List.of()));
    assertThrows(
        NullPointerException.class,
        () -> ProviderAuditEntries.filter(List.of(), "pinggy", null));
    assertThrows(NullPointerException.class, () -> ProviderAuditEntries.render(null));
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
