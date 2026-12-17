package dev.mbanucu.phonerouter.core;

/** Trivial JVM test for the Android-free core. */
public final class AppInfoTest {
    public static void main(String[] args) {
        assertEquals("phone-router", AppInfo.NAME);
        System.out.println("PASS AppInfoTest");
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
