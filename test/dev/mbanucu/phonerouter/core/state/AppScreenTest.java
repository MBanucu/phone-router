package dev.mbanucu.phonerouter.core.state;

/** JVM tests for the top-level app destinations including the network graph screen. */
public final class AppScreenTest {
  public static void main(String[] args) {
    graphDestinationIsExposedWithStableLabel();
    System.out.println("PASS AppScreenTest");
  }

  private static void graphDestinationIsExposedWithStableLabel() {
    assertEquals("Graph", AppScreen.GRAPH.label());
    assertEquals(7, AppScreen.values().length);
    assertEquals(AppScreen.GRAPH, AppScreen.valueOf("GRAPH"));
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
