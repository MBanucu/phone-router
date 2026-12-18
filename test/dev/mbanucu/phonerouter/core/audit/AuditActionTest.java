package dev.mbanucu.phonerouter.core.audit;

/** JVM tests for the audited emergency-control action wire values. */
public final class AuditActionTest {
  public static void main(String[] args) {
    emergencyActionsHaveStableWireValues();
    System.out.println("PASS AuditActionTest");
  }

  private static void emergencyActionsHaveStableWireValues() {
    assertEquals("rotate-all", AuditAction.ROTATE_ALL.wireValue());
    assertEquals("rotate-route", AuditAction.ROTATE_ROUTE.wireValue());
    assertEquals("kill-switch", AuditAction.KILL_SWITCH.wireValue());
    assertEquals("reenable", AuditAction.REENABLE.wireValue());
    assertEquals("create-gadget", AuditAction.CREATE_GADGET.wireValue());
    assertEquals("rotate-directory-token", AuditAction.ROTATE_DIRECTORY_TOKEN.wireValue());
    assertEquals("start", AuditAction.START.wireValue());
    assertEquals("stop", AuditAction.STOP.wireValue());
    assertEquals(AuditAction.ROTATE_ALL, AuditAction.fromWire("rotate-all"));
    assertEquals(AuditAction.ROTATE_ROUTE, AuditAction.fromWire("rotate-route"));
    assertEquals(AuditAction.KILL_SWITCH, AuditAction.fromWire("kill-switch"));
    assertEquals(AuditAction.REENABLE, AuditAction.fromWire("reenable"));
    assertEquals(AuditAction.CREATE_GADGET, AuditAction.fromWire("create-gadget"));
    assertEquals(
        AuditAction.ROTATE_DIRECTORY_TOKEN, AuditAction.fromWire("rotate-directory-token"));
    assertEquals(AuditAction.START, AuditAction.fromWire("start"));
    assertEquals(AuditAction.STOP, AuditAction.fromWire("stop"));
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
