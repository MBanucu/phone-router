package dev.mbanucu.phonerouter.core;

/** JVM test for the Android-free RouterService state and notification text. */
public final class ServiceStateTest {
    public static void main(String[] args) {
        stoppedStateOffersStartOnly();
        startedStateOffersStopOnly();
        transitionsAreIdempotent();
        System.out.println("PASS ServiceStateTest");
    }

    private static void stoppedStateOffersStartOnly() {
        ServiceState state = new ServiceState();
        assertEquals(false, state.isRunning());
        assertEquals("phone-router", state.title());
        assertEquals("Directory is stopped", state.text());
        assertEquals(true, state.startEnabled());
        assertEquals(false, state.stopEnabled());
        assertEquals("Stop", state.stopActionLabel());
        assertEquals("dev.mbanucu.phonerouter.action.START", ServiceState.ACTION_START);
        assertEquals("dev.mbanucu.phonerouter.action.STOP", ServiceState.ACTION_STOP);
    }

    private static void startedStateOffersStopOnly() {
        ServiceState state = new ServiceState();
        state.start();
        assertEquals(true, state.isRunning());
        assertEquals("Directory is running", state.text());
        assertEquals(false, state.startEnabled());
        assertEquals(true, state.stopEnabled());
    }

    private static void transitionsAreIdempotent() {
        ServiceState state = new ServiceState();
        state.start();
        state.start();
        assertEquals(true, state.isRunning());
        state.stop();
        state.stop();
        assertEquals(false, state.isRunning());
        assertEquals("Directory is stopped", state.text());
        assertEquals(true, state.startEnabled());
        assertEquals(false, state.stopEnabled());
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
