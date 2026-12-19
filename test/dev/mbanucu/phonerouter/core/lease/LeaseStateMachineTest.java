package dev.mbanucu.phonerouter.core.lease;

import java.util.List;
import java.util.Map;

/** JVM tests for the directory-owned endpoint lease state machine. */
public final class LeaseStateMachineTest {
  public static void main(String[] args) {
    advancesThroughTheNormalLifecycle();
    allowsFailClosedTerminalRetirementFromAnyLiveState();
    rejectsSkippingStatesAndLeavingRetired();
    parsesWireValuesFailClosed();
    System.out.println("PASS LeaseStateMachineTest");
  }

  private static void advancesThroughTheNormalLifecycle() {
    assertEquals(LeaseState.REGISTERED, LeaseStateMachine.transition(LeaseState.STARTED, LeaseState.REGISTERED));
    assertEquals(LeaseState.PUBLISHED, LeaseStateMachine.transition(LeaseState.REGISTERED, LeaseState.PUBLISHED));
    assertEquals(LeaseState.PROBING, LeaseStateMachine.transition(LeaseState.PUBLISHED, LeaseState.PROBING));
    assertEquals(LeaseState.ACTIVE, LeaseStateMachine.transition(LeaseState.PROBING, LeaseState.ACTIVE));
    assertEquals(LeaseState.DRAINING, LeaseStateMachine.transition(LeaseState.ACTIVE, LeaseState.DRAINING));
    assertEquals(LeaseState.RETIRED, LeaseStateMachine.transition(LeaseState.DRAINING, LeaseState.RETIRED));
  }

  private static void allowsFailClosedTerminalRetirementFromAnyLiveState() {
    for (LeaseState state : LeaseState.values()) {
      if (state != LeaseState.RETIRED) {
        assertEquals(LeaseState.RETIRED, LeaseStateMachine.transition(state, LeaseState.RETIRED));
      }
    }
  }

  private static void rejectsSkippingStatesAndLeavingRetired() {
    assertThrows(
        IllegalStateException.class,
        () -> LeaseStateMachine.transition(LeaseState.STARTED, LeaseState.ACTIVE));
    assertThrows(
        IllegalStateException.class,
        () -> LeaseStateMachine.transition(LeaseState.PROBING, LeaseState.DRAINING));
    assertThrows(
        IllegalStateException.class,
        () -> LeaseStateMachine.transition(LeaseState.RETIRED, LeaseState.STARTED));
  }

  private static void parsesWireValuesFailClosed() {
    assertEquals("started", LeaseState.STARTED.wireValue());
    assertEquals(LeaseState.RETIRED, LeaseState.fromWire("retired"));
    assertThrows(IllegalArgumentException.class, () -> LeaseState.fromWire("running"));
  }

  private static void assertThrows(Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but got " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  @SuppressWarnings("unused")
  private static final List<Map<String, Object>> UNUSED = List.of();
}
