package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import java.util.List;

/** JVM tests for export redaction of secrets and private addresses. */
public final class AuditExportTest {
  public static void main(String[] args) {
    redactsSecretsAndPrivateAddressesButKeepsPublicValues();
    formatsJsonLinesForEachEntry();
    System.out.println("PASS AuditExportTest");
  }

  private static void redactsSecretsAndPrivateAddressesButKeepsPublicValues() {
    String redacted =
        ExportRedactor.redact(
            "Bearer top.secret-token-123 token: hunter2 secret=value password: letmein "
                + "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef "
                + "10.1.2.3 172.16.0.4 192.168.0.5 169.254.1.2 100.64.1.2 127.0.0.1 "
                + "[::1] fe80::1 fd00::1 localhost desk.local printer.lan "
                + "https://one.trycloudflare.com/public laptop-agent 192.0.2.10 "
                + "ngrok_pat_fake_redaction_only");

    assertNotContains(redacted, "top.secret-token-123");
    assertNotContains(redacted, "hunter2");
    assertNotContains(redacted, "value");
    assertNotContains(redacted, "letmein");
    assertNotContains(redacted, "0123456789abcdef");
    assertNotContains(redacted, "10.1.2.3");
    assertNotContains(redacted, "172.16.0.4");
    assertNotContains(redacted, "192.168.0.5");
    assertNotContains(redacted, "169.254.1.2");
    assertNotContains(redacted, "100.64.1.2");
    assertNotContains(redacted, "127.0.0.1");
    assertNotContains(redacted, "::1");
    assertNotContains(redacted, "fe80::1");
    assertNotContains(redacted, "fd00::1");
    assertNotContains(redacted, "localhost");
    assertNotContains(redacted, "desk.local");
    assertNotContains(redacted, "printer.lan");
    assertContains("[redacted-secret]", redacted);
    assertContains("[redacted-private-address]", redacted);
    assertContains("https://one.trycloudflare.com/public", redacted);
    assertContains("laptop-agent", redacted);
    assertContains("192.0.2.10", redacted);
    assertNotContains(redacted, "ngrok_pat_fake_redaction_only");
  }

  private static void formatsJsonLinesForEachEntry() {
    AuditEntry safe =
        new AuditEntry(
            1_700_000_000_000L,
            AuditAction.SELECT_PROVIDER,
            "herdr",
            "phone",
            0L,
            "selected pinggy");
    AuditEntry secretive =
        new AuditEntry(
            1_700_000_001_000L,
            AuditAction.RESOLVE,
            "docs",
            "10.0.0.7",
            1L,
            "Bearer abcdef token=xyz");

    String formatted = AuditExport.format(List.of(safe, secretive));

    assertEquals(
        "{\"occurredAt\":1700000000000,\"action\":\"select-provider\",\"service\":\"herdr\","
            + "\"actor\":\"phone\",\"generation\":0,\"reason\":\"selected pinggy\"}",
        formatted.split("\n")[0]);
    String second = formatted.split("\n")[1];
    assertNotContains(second, "10.0.0.7");
    assertNotContains(second, "abcdef");
    assertNotContains(second, "xyz");
    assertContains("\"actor\":\"[redacted-private-address]\"", second);
    assertEquals("", AuditExport.format(List.of()));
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
