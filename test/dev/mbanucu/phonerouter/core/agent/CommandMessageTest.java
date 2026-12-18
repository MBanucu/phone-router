package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.List;
import java.util.Optional;

/** JVM tests for phone-to-owner command and acknowledgement wire messages. */
public final class CommandMessageTest {
  public static void main(String[] args) {
    parsesAndSerializesEveryCommandType();
    rejectsUnknownCommandAndBadCommandFields();
    rejectsNonCommandMessageType();
    parsesAndSerializesAck();
    parseIfPresentRecognizesOnlyAckMessages();
    rejectsBlankAckFields();
    System.out.println("PASS CommandMessageTest");
  }

  private static void parsesAndSerializesEveryCommandType() {
    for (CommandType type : CommandType.values()) {
      String json =
          "{\"type\":\"command\",\"commandId\":\"cmd-1\",\"command\":\""
              + type.wireValue()
              + "\",\"service\":\"herdr\",\"deadline\":1700000015000"
              + (type == CommandType.SUPERVISE ? ",\"providers\":[\"pinggy\"]" : "")
              + "}";

      AgentCommand command = AgentCommand.fromJson(json);

      assertEquals("cmd-1", command.commandId());
      assertEquals("herdr", command.service());
      assertEquals(type, command.type());
      assertEquals(1_700_000_015_000L, command.deadline());
      assertEquals(
          type == CommandType.SUPERVISE ? List.of(TunnelProvider.PINGGY) : List.of(),
          command.providerOrder());
      assertEquals(json, command.toJson());
    }
  }

  private static void rejectsUnknownCommandAndBadCommandFields() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            AgentCommand.fromJson(
                "{\"type\":\"command\",\"commandId\":\"cmd-1\",\"command\":\"restart\","
                    + "\"service\":\"herdr\",\"deadline\":10}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            AgentCommand.fromJson(
                "{\"type\":\"command\",\"commandId\":\"cmd-1\",\"command\":\"rotate-now\","
                    + "\"service\":\" \",\"deadline\":10}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            AgentCommand.fromJson(
                "{\"type\":\"command\",\"commandId\":\"cmd-1\",\"command\":\"rotate-now\","
                    + "\"service\":\"herdr\",\"deadline\":-1}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> new AgentCommand(" ", "herdr", CommandType.ROTATE_NOW, 10L));
    assertThrows(
        IllegalArgumentException.class, () -> new AgentCommand("cmd-1", "herdr", null, 10L));
  }

  private static void rejectsNonCommandMessageType() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                AgentCommand.fromJson(
                    "{\"type\":\"heartbeat\",\"commandId\":\"cmd-1\",\"command\":\"teardown\","
                        + "\"service\":\"herdr\",\"deadline\":10}"));

    assertContains("type", error.getMessage());
  }

  private static void parsesAndSerializesAck() {
    String json = "{\"type\":\"command.ack\",\"commandId\":\"cmd-1\",\"service\":\"herdr\"}";

    CommandAck ack = CommandAck.fromJson(json);

    assertEquals("cmd-1", ack.commandId());
    assertEquals("herdr", ack.service());
    assertEquals(json, ack.toJson());
  }

  private static void parseIfPresentRecognizesOnlyAckMessages() {
    Optional<CommandAck> ack =
        CommandAck.parseIfPresent(
            "{\"type\":\"command.ack\",\"commandId\":\"cmd-1\",\"service\":\"herdr\"}");

    assertEquals(Optional.of(new CommandAck("cmd-1", "herdr")), ack);
    assertEquals(Optional.empty(), CommandAck.parseIfPresent("hello agent"));
    assertEquals(
        Optional.empty(),
        CommandAck.parseIfPresent(
            "{\"type\":\"command\",\"commandId\":\"cmd-1\",\"command\":\"teardown\","
                + "\"service\":\"herdr\",\"deadline\":10}"));
  }

  private static void rejectsBlankAckFields() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CommandAck.fromJson(
                "{\"type\":\"command.ack\",\"commandId\":\" \",\"service\":\"herdr\"}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CommandAck.fromJson(
                "{\"type\":\"command.ack\",\"commandId\":\"cmd-1\",\"service\":\"\"}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            CommandAck.fromJson(
                "{\"type\":\"error\",\"commandId\":\"cmd-1\",\"service\":\"herdr\"}"));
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
