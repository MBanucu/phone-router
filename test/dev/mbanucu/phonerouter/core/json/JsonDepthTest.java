package dev.mbanucu.phonerouter.core.json;

/** JVM tests for bounded JSON parser nesting depth. */
public final class JsonDepthTest {
  private static final int DEPTH_LIMIT = 64;

  public static void main(String[] args) {
    parsesWithinDepthLimit();
    rejectsDeepNestingWithoutStackOverflow();
    System.out.println("PASS JsonDepthTest");
  }

  private static void parsesWithinDepthLimit() {
    String nested = "[".repeat(DEPTH_LIMIT) + "]".repeat(DEPTH_LIMIT);

    Object parsed = Json.parse(nested);

    assertTrue(parsed instanceof java.util.List, "depth limit document must parse as an array");
  }

  private static void rejectsDeepNestingWithoutStackOverflow() {
    String nested = "[".repeat(100_000) + "]".repeat(100_000);

    try {
      Json.parse(nested);
      throw new AssertionError("expected deep JSON nesting to be rejected");
    } catch (JsonException expected) {
      if (expected.getMessage() == null || expected.getMessage().isBlank()) {
        throw new AssertionError("rejection must name the violated expectation");
      }
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
