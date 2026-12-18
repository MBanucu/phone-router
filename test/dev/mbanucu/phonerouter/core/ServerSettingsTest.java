package dev.mbanucu.phonerouter.core;

/** JVM test for server port settings. */
public final class ServerSettingsTest {
  public static void main(String[] args) {
    defaultPortIs8787();
    validStoredPortIsUsed();
    invalidStoredPortFallsBackToDefault();
    defaultBindModeIsLoopback();
    storedBindModesAreParsed();
    noBindModeUsesWildcardAddress();
    invalidBindModeFallsBackToLoopback();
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

  private static void defaultBindModeIsLoopback() {
    assertEquals("bind_mode", ServerSettings.BIND_MODE_KEY);
    assertEquals(ServerSettings.BindMode.LOOPBACK, ServerSettings.DEFAULT_BIND_MODE);
    assertEquals(ServerSettings.BindMode.LOOPBACK, ServerSettings.bindModeFromStoredValue(null));
    assertEquals("loopback", ServerSettings.BindMode.LOOPBACK.storedValue());
    assertEquals("127.0.0.1", ServerSettings.BindMode.LOOPBACK.address());
  }

  private static void storedBindModesAreParsed() {
    assertEquals(
        ServerSettings.BindMode.LOOPBACK, ServerSettings.bindModeFromStoredValue("loopback"));
    assertEquals(ServerSettings.BindMode.LAN, ServerSettings.bindModeFromStoredValue("lan"));
    assertEquals(
        ServerSettings.BindMode.HOTSPOT, ServerSettings.bindModeFromStoredValue("hotspot"));
    assertEquals("127.0.0.1", ServerSettings.BindMode.LAN.address());
    assertEquals("127.0.0.1", ServerSettings.BindMode.HOTSPOT.address());
  }

  private static void noBindModeUsesWildcardAddress() {
    for (ServerSettings.BindMode mode : ServerSettings.BindMode.values()) {
      assertEquals("127.0.0.1", mode.address());
    }
  }

  private static void invalidBindModeFallsBackToLoopback() {
    assertEquals(ServerSettings.BindMode.LOOPBACK, ServerSettings.bindModeFromStoredValue(""));
    assertEquals(ServerSettings.BindMode.LOOPBACK, ServerSettings.bindModeFromStoredValue("bogus"));
    assertEquals(
        ServerSettings.BindMode.LOOPBACK, ServerSettings.bindModeFromStoredValue("0.0.0.0"));
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
