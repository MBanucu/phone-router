package dev.mbanucu.phonerouter.core.handover;

import java.util.Optional;

/** JVM tests for the handover ACK wire message. */
public final class HandoverMessageTest {
  public static void main(String[] args) {
    parsesAndSerializesAck();
    parseIfPresentRecognizesOnlyAckMessages();
    rejectsInvalidAckFields();
    System.out.println("PASS HandoverMessageTest");
  }

  private static void parsesAndSerializesAck() {
    String json =
        "{\"type\":\"endpoint.ack\",\"handoverId\":\"handover-1\",\"service\":\"herdr\","
            + "\"activeSessionsOnOld\":2}";

    EndpointAck ack = EndpointAck.fromJson(json);

    assertEquals("handover-1", ack.handoverId());
    assertEquals("herdr", ack.service());
    assertEquals(2, ack.activeSessionsOnOld());
    assertEquals(json, ack.toJson());
  }

  private static void parseIfPresentRecognizesOnlyAckMessages() {
    Optional<EndpointAck> ack =
        EndpointAck.parseIfPresent(
            "{\"type\":\"endpoint.ack\",\"handoverId\":\"handover-1\",\"service\":\"herdr\","
                + "\"activeSessionsOnOld\":0}");

    assertEquals(Optional.of(new EndpointAck("handover-1", "herdr", 0)), ack);
    assertEquals(Optional.empty(), EndpointAck.parseIfPresent("hello"));
    assertEquals(
        Optional.empty(),
        EndpointAck.parseIfPresent(
            "{\"type\":\"endpoint.changed\",\"service\":\"herdr\",\"generation\":2}"));
  }

  private static void rejectsInvalidAckFields() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            EndpointAck.fromJson(
                "{\"type\":\"endpoint.ack\",\"handoverId\":\" \",\"service\":\"herdr\","
                    + "\"activeSessionsOnOld\":0}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            EndpointAck.fromJson(
                "{\"type\":\"endpoint.ack\",\"handoverId\":\"handover-1\",\"service\":\"\","
                    + "\"activeSessionsOnOld\":0}"));
    assertThrows(IllegalArgumentException.class, () -> new EndpointAck("handover-1", "herdr", -1));
    assertThrows(IllegalArgumentException.class, () -> EndpointAck.fromJson("\"not an object\""));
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

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
