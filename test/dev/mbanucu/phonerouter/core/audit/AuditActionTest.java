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
    assertEquals("set-ngrok-token", AuditAction.SET_NGROK_TOKEN.wireValue());
    assertEquals("ngrok-quota-error", AuditAction.NGROK_QUOTA_ERROR.wireValue());
    assertEquals("create-route", AuditAction.CREATE_ROUTE.wireValue());
    assertEquals("update-route", AuditAction.UPDATE_ROUTE.wireValue());
    assertEquals("delete-route", AuditAction.DELETE_ROUTE.wireValue());
    assertEquals("set-domain", AuditAction.SET_DOMAIN.wireValue());
    assertEquals(AuditAction.ROTATE_ALL, AuditAction.fromWire("rotate-all"));
    assertEquals(AuditAction.ROTATE_ROUTE, AuditAction.fromWire("rotate-route"));
    assertEquals(AuditAction.KILL_SWITCH, AuditAction.fromWire("kill-switch"));
    assertEquals(AuditAction.REENABLE, AuditAction.fromWire("reenable"));
    assertEquals(AuditAction.CREATE_GADGET, AuditAction.fromWire("create-gadget"));
    assertEquals(
        AuditAction.ROTATE_DIRECTORY_TOKEN, AuditAction.fromWire("rotate-directory-token"));
    assertEquals(AuditAction.START, AuditAction.fromWire("start"));
    assertEquals(AuditAction.STOP, AuditAction.fromWire("stop"));
    assertEquals(AuditAction.SET_NGROK_TOKEN, AuditAction.fromWire("set-ngrok-token"));
    assertEquals(AuditAction.NGROK_QUOTA_ERROR, AuditAction.fromWire("ngrok-quota-error"));
    assertEquals(AuditAction.CREATE_ROUTE, AuditAction.fromWire("create-route"));
    assertEquals(AuditAction.UPDATE_ROUTE, AuditAction.fromWire("update-route"));
    assertEquals(AuditAction.DELETE_ROUTE, AuditAction.fromWire("delete-route"));
    assertEquals(AuditAction.SET_DOMAIN, AuditAction.fromWire("set-domain"));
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
