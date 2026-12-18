package dev.mbanucu.phonerouter.core;

/** JVM test for server port settings. */
public final class ServerSettingsTest {
    public static void main(String[] args) {
        defaultPortIs8787();
        validStoredPortIsUsed();
        invalidStoredPortFallsBackToDefault();
        System.out.println("PASS ServerSettingsTest");
    }

    private static void defaultPortIs8787() {
        assertEquals(8787, ServerSettings.DEFAULT_PORT);
        assertEquals(8787, ServerSettings.portFromStoredValue(ServerSettings.DEFAULT_PORT));
    }

    private static void validStoredPortIsUsed() {
        assertEquals(9000, ServerSettings.portFromStoredValue(9000));
        assertEquals(1, ServerSettings.portFromStoredValue(1));
        assertEquals(65535, ServerSettings.portFromStoredValue(65535));
    }

    private static void invalidStoredPortFallsBackToDefault() {
        assertEquals(8787, ServerSettings.portFromStoredValue(0));
        assertEquals(8787, ServerSettings.portFromStoredValue(-1));
        assertEquals(8787, ServerSettings.portFromStoredValue(65536));
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
