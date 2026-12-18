package dev.mbanucu.phonerouter.core;

/** JVM tests for the Android-free battery exemption status shown in the admin UI. */
public final class BatteryExemptionStatusTest {
  public static void main(String[] args) {
    ignoringOptimizationsShowsExemptWithoutRequest();
    optimizedStatusRequestsExemption();
    System.out.println("PASS BatteryExemptionStatusTest");
  }

  private static void ignoringOptimizationsShowsExemptWithoutRequest() {
    BatteryExemptionStatus status = BatteryExemptionStatus.fromIgnoringOptimizations(true);

    assertEquals(BatteryExemptionStatus.EXEMPT, status);
    assertEquals(false, status.requiresRequest());
    assertEquals("Battery optimization: exempt", status.statusText());
  }

  private static void optimizedStatusRequestsExemption() {
    BatteryExemptionStatus status = BatteryExemptionStatus.fromIgnoringOptimizations(false);

    assertEquals(BatteryExemptionStatus.OPTIMIZED, status);
    assertEquals(true, status.requiresRequest());
    assertEquals("Battery optimization: not exempt", status.statusText());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
