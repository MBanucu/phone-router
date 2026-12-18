package dev.mbanucu.phonerouter.core;

/** JVM tests for one-route rotation outcomes. */
public final class RouteRotationTest {
  public static void main(String[] args) {
    describesManagedAndAgentOrderOutcomes();
    rejectsInvalidOutcomes();
    System.out.println("PASS RouteRotationTest");
  }

  private static void describesManagedAndAgentOrderOutcomes() {
    RouteRotation managed = new RouteRotation("herdr", true, false);
    RouteRotation agent = new RouteRotation("herdr", false, true);

    assertEquals("herdr", managed.route());
    assertEquals(true, managed.managedRotated());
    assertEquals(false, managed.agentOrdered());
    assertEquals("Rotated endpoint for herdr", managed.describe());
    assertEquals("Ordered rotate-now for herdr", agent.describe());
  }

  private static void rejectsInvalidOutcomes() {
    assertThrows(IllegalArgumentException.class, () -> new RouteRotation(" ", true, false));
    assertThrows(NullPointerException.class, () -> new RouteRotation(null, true, false));
    assertThrows(IllegalArgumentException.class, () -> new RouteRotation("herdr", false, false));
    assertThrows(IllegalArgumentException.class, () -> new RouteRotation("herdr", true, true));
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

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
