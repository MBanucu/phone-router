package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** JVM tests for the pure ACK-handover state machine. */
public final class HandoverStateMachineTest {
  private static final long STARTED_AT = 1_000L;
  private static final long ACK_DEADLINE = 61_000L;
  private static final long DRAIN_GRACE = 5_000L;

  public static void main(String[] args) {
    allAcknowledgementsRetireAfterDrainGrace();
    drainGraceStopsAtDeadline();
    deadlineRetiresWithMissingAckers();
    offlineSubscriberAtStartIsNotRequired();
    pullOnlySubscriberAtStartDoesNotBlock();
    noRequiredSubscribersRetireAfterDrainGrace();
    midHandoverJoinerIsNotRequired();
    leakSkipsBarrierAndRetiresImmediately();
    revokeSkipsBarrierAndRetiresImmediately();
    overlapTimerRetiresAtDeadlineIgnoringAcks();
    immediateModeRetiresAtStart();
    duplicateAcknowledgementKeepsFirstActiveSessions();
    rejectsInvalidStart();
    System.out.println("PASS HandoverStateMachineTest");
  }

  private static void allAcknowledgementsRetireAfterDrainGrace() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                List.of(
                    connected("agent-a", SubscriberKind.ACK_CAPABLE),
                    connected("agent-b", SubscriberKind.ACK_CAPABLE))));

    assertEquals(Set.of("agent-a", "agent-b"), handover.requiredSubscribers());
    assertEquals(HandoverState.AWAITING_ACKS, handover.state(STARTED_AT + 1_000L));
    assertEquals(AckOutcome.RECORDED, handover.acknowledge("agent-a", 2, STARTED_AT + 2_000L));
    assertEquals(HandoverState.AWAITING_ACKS, handover.state(STARTED_AT + 2_500L));
    assertEquals(AckOutcome.RECORDED, handover.acknowledge("agent-b", 0, STARTED_AT + 3_000L));

    assertEquals(HandoverState.DRAINING, handover.state(STARTED_AT + 7_999L));
    assertEquals(Optional.empty(), handover.retirement(STARTED_AT + 7_999L));

    assertEquals(HandoverState.RETIRED, handover.state(STARTED_AT + 8_000L));
    Optional<HandoverRetirement> retirement = handover.retirement(STARTED_AT + 8_000L);
    HandoverRetirement expected =
        new HandoverRetirement(
            "handover-1",
            "herdr",
            1L,
            2L,
            HandoverReason.ROTATION,
            STARTED_AT + 8_000L,
            List.of(),
            List.of(
                new Acknowledgement("agent-a", 2, STARTED_AT + 2_000L),
                new Acknowledgement("agent-b", 0, STARTED_AT + 3_000L)));
    assertEquals(Optional.of(expected), retirement);
    assertEquals(2, retirement.orElseThrow().activeSessionsOnOld());
    assertEquals(AckOutcome.DUPLICATE, handover.acknowledge("agent-a", 9, STARTED_AT + 9_000L));
  }

  private static void drainGraceStopsAtDeadline() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.FAILOVER,
                List.of(connected("agent-a", SubscriberKind.ACK_CAPABLE))));

    handover.acknowledge("agent-a", 0, STARTED_AT + 58_000L);

    assertEquals(HandoverState.DRAINING, handover.state(ACK_DEADLINE - 1L));
    assertEquals(HandoverState.RETIRED, handover.state(ACK_DEADLINE));
    assertEquals(ACK_DEADLINE, handover.retirement(ACK_DEADLINE).orElseThrow().retiredAt());
  }

  private static void deadlineRetiresWithMissingAckers() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                List.of(
                    connected("agent-a", SubscriberKind.ACK_CAPABLE),
                    connected("agent-b", SubscriberKind.ACK_CAPABLE))));
    handover.acknowledge("agent-a", 1, STARTED_AT + 2_000L);

    assertEquals(HandoverState.AWAITING_ACKS, handover.state(ACK_DEADLINE - 1L));
    assertEquals(Optional.empty(), handover.retirement(ACK_DEADLINE - 1L));

    assertEquals(HandoverState.RETIRED, handover.state(ACK_DEADLINE));
    HandoverRetirement retirement = handover.retirement(ACK_DEADLINE).orElseThrow();
    assertEquals(ACK_DEADLINE, retirement.retiredAt());
    assertEquals(List.of("agent-b"), retirement.missingSubscribers());
    assertEquals(List.of("agent-a", "agent-b"), List.copyOf(handover.requiredSubscribers()));
    assertEquals(AckOutcome.RETIRED, handover.acknowledge("agent-b", 0, ACK_DEADLINE));

    HandoverRetirement afterLateAck = handover.retirement(ACK_DEADLINE + 1_000L).orElseThrow();
    assertEquals(List.of("agent-b"), afterLateAck.missingSubscribers());
  }

  private static void offlineSubscriberAtStartIsNotRequired() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                List.of(
                    connected("agent-a", SubscriberKind.ACK_CAPABLE),
                    offline("agent-b", SubscriberKind.ACK_CAPABLE))));

    assertEquals(Set.of("agent-a"), handover.requiredSubscribers());
    handover.acknowledge("agent-a", 0, STARTED_AT + 2_000L);

    HandoverRetirement retirement =
        handover.retirement(STARTED_AT + 2_000L + DRAIN_GRACE).orElseThrow();
    assertEquals(List.of(), retirement.missingSubscribers());
  }

  private static void pullOnlySubscriberAtStartDoesNotBlock() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                List.of(
                    connected("browser", SubscriberKind.PULL_ONLY),
                    connected("agent-a", SubscriberKind.ACK_CAPABLE))));

    assertEquals(Set.of("agent-a"), handover.requiredSubscribers());
    assertEquals(AckOutcome.NOT_REQUIRED, handover.acknowledge("browser", 0, STARTED_AT + 1_500L));
  }

  private static void noRequiredSubscribersRetireAfterDrainGrace() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                List.of(
                    offline("agent-b", SubscriberKind.ACK_CAPABLE),
                    connected("browser", SubscriberKind.PULL_ONLY))));

    assertEquals(Set.of(), handover.requiredSubscribers());
    assertEquals(HandoverState.DRAINING, handover.state(STARTED_AT));
    assertEquals(Optional.empty(), handover.retirement(STARTED_AT + DRAIN_GRACE - 1L));
    assertEquals(
        STARTED_AT + DRAIN_GRACE,
        handover.retirement(STARTED_AT + DRAIN_GRACE).orElseThrow().retiredAt());
  }

  private static void midHandoverJoinerIsNotRequired() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                List.of(connected("agent-a", SubscriberKind.ACK_CAPABLE))));

    handover.subscriberJoined("late-agent", SubscriberKind.ACK_CAPABLE, STARTED_AT + 1_000L);

    assertEquals(Set.of("agent-a"), handover.requiredSubscribers());
    assertEquals(
        AckOutcome.NOT_REQUIRED, handover.acknowledge("late-agent", 0, STARTED_AT + 1_500L));
    handover.acknowledge("agent-a", 0, STARTED_AT + 2_000L);

    HandoverRetirement retirement =
        handover.retirement(STARTED_AT + 2_000L + DRAIN_GRACE).orElseThrow();
    assertEquals(List.of(), retirement.missingSubscribers());
  }

  private static void leakSkipsBarrierAndRetiresImmediately() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.LEAK,
                List.of(
                    connected("agent-a", SubscriberKind.ACK_CAPABLE),
                    connected("agent-b", SubscriberKind.ACK_CAPABLE))));

    assertEquals(HandoverState.RETIRED, handover.state(STARTED_AT));
    HandoverRetirement retirement = handover.retirement(STARTED_AT).orElseThrow();
    assertEquals(STARTED_AT, retirement.retiredAt());
    assertEquals(List.of("agent-a", "agent-b"), retirement.missingSubscribers());
    assertEquals(AckOutcome.RETIRED, handover.acknowledge("agent-a", 0, STARTED_AT));
  }

  private static void revokeSkipsBarrierAndRetiresImmediately() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.REVOKE, List.of(connected("agent-a", SubscriberKind.ACK_CAPABLE))));

    assertEquals(HandoverState.RETIRED, handover.state(STARTED_AT));
    assertEquals(STARTED_AT, handover.retirement(STARTED_AT).orElseThrow().retiredAt());
  }

  private static void overlapTimerRetiresAtDeadlineIgnoringAcks() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                HandoverMode.OVERLAP_TIMER,
                List.of(
                    connected("agent-a", SubscriberKind.ACK_CAPABLE),
                    connected("agent-b", SubscriberKind.ACK_CAPABLE))));

    assertEquals(HandoverState.DRAINING, handover.state(STARTED_AT));
    handover.acknowledge("agent-a", 1, STARTED_AT + 2_000L);
    handover.acknowledge("agent-b", 0, STARTED_AT + 2_500L);

    assertEquals(HandoverState.DRAINING, handover.state(STARTED_AT + 3_000L));
    assertEquals(Optional.empty(), handover.retirement(ACK_DEADLINE - 1L));

    assertEquals(HandoverState.RETIRED, handover.state(ACK_DEADLINE));
    HandoverRetirement retirement = handover.retirement(ACK_DEADLINE).orElseThrow();
    assertEquals(ACK_DEADLINE, retirement.retiredAt());
    assertEquals(List.of(), retirement.missingSubscribers());
    assertEquals(1, retirement.activeSessionsOnOld());
  }

  private static void immediateModeRetiresAtStart() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                HandoverMode.IMMEDIATE,
                List.of(
                    connected("agent-a", SubscriberKind.ACK_CAPABLE),
                    connected("agent-b", SubscriberKind.ACK_CAPABLE))));

    assertEquals(HandoverState.RETIRED, handover.state(STARTED_AT));
    HandoverRetirement retirement = handover.retirement(STARTED_AT).orElseThrow();
    assertEquals(STARTED_AT, retirement.retiredAt());
    assertEquals(List.of("agent-a", "agent-b"), retirement.missingSubscribers());
    assertEquals(AckOutcome.RETIRED, handover.acknowledge("agent-a", 0, STARTED_AT));
  }

  private static void duplicateAcknowledgementKeepsFirstActiveSessions() {
    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                List.of(connected("agent-a", SubscriberKind.ACK_CAPABLE))));

    assertEquals(AckOutcome.RECORDED, handover.acknowledge("agent-a", 3, STARTED_AT + 1_000L));
    assertEquals(AckOutcome.DUPLICATE, handover.acknowledge("agent-a", 7, STARTED_AT + 2_000L));

    assertEquals(
        List.of(new Acknowledgement("agent-a", 3, STARTED_AT + 1_000L)),
        handover.acknowledgements());
    assertEquals(
        STARTED_AT + 1_000L + DRAIN_GRACE,
        handover.retirement(STARTED_AT + 1_000L + DRAIN_GRACE).orElseThrow().retiredAt());
  }

  private static void rejectsInvalidStart() {
    IllegalArgumentException deadlineError =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new HandoverStart(
                    "handover-1",
                    "herdr",
                    1L,
                    2L,
                    HandoverReason.ROTATION,
                    HandoverMode.ACK_BARRIER,
                    STARTED_AT,
                    STARTED_AT,
                    DRAIN_GRACE,
                    List.of()));
    assertContains("ackDeadline", deadlineError.getMessage());

    IllegalArgumentException duplicateError =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new HandoverStart(
                    "handover-1",
                    "herdr",
                    1L,
                    2L,
                    HandoverReason.ROTATION,
                    HandoverMode.ACK_BARRIER,
                    STARTED_AT,
                    ACK_DEADLINE,
                    DRAIN_GRACE,
                    List.of(
                        connected("agent-a", SubscriberKind.ACK_CAPABLE),
                        offline("agent-a", SubscriberKind.ACK_CAPABLE))));
    assertContains("subscriber", duplicateError.getMessage());

    IllegalArgumentException modeError =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new HandoverStart(
                    "handover-1",
                    "herdr",
                    1L,
                    2L,
                    HandoverReason.ROTATION,
                    null,
                    STARTED_AT,
                    ACK_DEADLINE,
                    DRAIN_GRACE,
                    List.of()));
    assertContains("mode", modeError.getMessage());

    HandoverStateMachine handover =
        new HandoverStateMachine(
            start(
                HandoverReason.ROTATION,
                List.of(connected("agent-a", SubscriberKind.ACK_CAPABLE))));
    assertThrows(
        IllegalArgumentException.class, () -> handover.acknowledge("agent-a", -1, STARTED_AT));
    assertThrows(IllegalArgumentException.class, () -> handover.state(STARTED_AT - 1L));
  }

  private static HandoverStart start(HandoverReason reason, List<HandoverSubscriber> subscribers) {
    return start(reason, HandoverMode.ACK_BARRIER, subscribers);
  }

  private static HandoverStart start(
      HandoverReason reason, HandoverMode mode, List<HandoverSubscriber> subscribers) {
    return new HandoverStart(
        "handover-1",
        "herdr",
        1L,
        2L,
        reason,
        mode,
        STARTED_AT,
        ACK_DEADLINE,
        DRAIN_GRACE,
        subscribers);
  }

  private static HandoverSubscriber connected(String id, SubscriberKind kind) {
    return new HandoverSubscriber(id, kind, SubscriberPresence.CONNECTED);
  }

  private static HandoverSubscriber offline(String id, SubscriberKind kind) {
    return new HandoverSubscriber(id, kind, SubscriberPresence.OFFLINE);
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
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
