package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;

/** JVM tests for parsing and validating an agent heartbeat message. */
public final class HeartbeatMessageTest {
  public static void main(String[] args) {
    parsesHeartbeatFromJson();
    serializesHeartbeatToJson();
    rejectsBlankService();
    rejectsNonPositiveGeneration();
    rejectsUnknownHealth();
    System.out.println("PASS HeartbeatMessageTest");
  }

  private static void parsesHeartbeatFromJson() {
    HeartbeatMessage heartbeat =
        HeartbeatMessage.fromJson(
            "{\"service\":\"herdr\",\"generation\":2,\"health\":\"healthy\"}");

    assertEquals("herdr", heartbeat.service());
    assertEquals(2L, heartbeat.generation());
    assertEquals(EndpointHealth.HEALTHY, heartbeat.health());
  }

  private static void serializesHeartbeatToJson() {
    HeartbeatMessage heartbeat = new HeartbeatMessage("herdr", 2L, EndpointHealth.UNHEALTHY);

    assertEquals(
        "{\"service\":\"herdr\",\"generation\":2,\"health\":\"unhealthy\"}", heartbeat.toJson());
  }

  private static void rejectsBlankService() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                HeartbeatMessage.fromJson(
                    "{\"service\":\" \",\"generation\":1,\"health\":\"healthy\"}"));

    assertContains("service", error.getMessage());
  }

  private static void rejectsNonPositiveGeneration() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () -> new HeartbeatMessage("herdr", 0L, EndpointHealth.HEALTHY));

    assertContains("generation", error.getMessage());
  }

  private static void rejectsUnknownHealth() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                HeartbeatMessage.fromJson(
                    "{\"service\":\"herdr\",\"generation\":1,\"health\":\"great\"}"));

    assertContains("EndpointHealth", error.getMessage());
  }

  private static <T extends Throwable> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (Throwable thrown) {
      if (type.isInstance(thrown)) {
        return type.cast(thrown);
      }
      throw new AssertionError(
          "expected <" + type.getSimpleName() + "> but got <" + thrown + ">", thrown);
    }
    throw new AssertionError("expected <" + type.getSimpleName() + "> but nothing was thrown");
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
