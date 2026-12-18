package dev.mbanucu.phonerouter.core.audit;

/** JVM tests for the audited emergency-control action wire values. */
public final class AuditActionTest {
  public static void main(String[] args) {
    emergencyActionsHaveStableWireValues();
    System.out.println("PASS AuditActionTest");
  }

  private static void emergencyActionsHaveStableWireValues() {
    assertEquals("rotate-all", AuditAction.ROTATE_ALL.wireValue());
    assertEquals("kill-switch", AuditAction.KILL_SWITCH.wireValue());
    assertEquals("reenable", AuditAction.REENABLE.wireValue());
    assertEquals(AuditAction.ROTATE_ALL, AuditAction.fromWire("rotate-all"));
    assertEquals(AuditAction.KILL_SWITCH, AuditAction.fromWire("kill-switch"));
    assertEquals(AuditAction.REENABLE, AuditAction.fromWire("reenable"));
    try {
      AuditAction.fromWire("unknown");
      throw new AssertionError("expected unknown action rejection");
    } catch (IllegalArgumentException expected) {
      // expected
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
