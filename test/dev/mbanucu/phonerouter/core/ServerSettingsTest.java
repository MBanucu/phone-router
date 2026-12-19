package dev.mbanucu.phonerouter.core;

/** JVM test for server port settings. */
public final class ServerSettingsTest {
  public static void main(String[] args) {
    defaultPortIs8787();
    validStoredPortIsUsed();
    invalidStoredPortFallsBackToDefault();
    defaultBindModeIsLoopback();
    storedBindModesAreParsed();
    directoryDomainNormalizesHostsAndRejectsInvalidValues();
    requiredDirectoryDomainFailsClosed();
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

  private static void directoryDomainNormalizesHostsAndRejectsInvalidValues() {
    assertEquals("directory_domain", ServerSettings.DOMAIN_KEY);
    assertEquals("ngrok_usage_month", ServerSettings.NGROK_USAGE_MONTH_KEY);
    assertEquals("ngrok_usage_requests", ServerSettings.NGROK_USAGE_REQUESTS_KEY);
    assertEquals("ngrok_usage_bytes", ServerSettings.NGROK_USAGE_BYTES_KEY);
    assertEquals("ngrok_access_token", ServerSettings.NGROK_TOKEN_KEY);
    assertEquals("quota_source", ServerSettings.QUOTA_SOURCE_KEY);
    assertEquals("ngrok_oauth_access_token", ServerSettings.NGROK_OAUTH_ACCESS_TOKEN_KEY);
    assertEquals("ngrok_oauth_refresh_token", ServerSettings.NGROK_OAUTH_REFRESH_TOKEN_KEY);
    assertEquals("ngrok_oauth_expires_at", ServerSettings.NGROK_OAUTH_EXPIRES_AT_KEY);
    assertEquals("ngrok_oauth_scope", ServerSettings.NGROK_OAUTH_SCOPE_KEY);
    assertEquals("ngrok_account_source", ServerSettings.NGROK_CACHE_SOURCE_KEY);
    assertEquals("ngrok_account_http_requests", ServerSettings.NGROK_CACHE_HTTP_REQUESTS_KEY);
    assertEquals("ngrok_account_http_limit", ServerSettings.NGROK_CACHE_HTTP_LIMIT_KEY);
    assertEquals("ngrok_account_bytes_out", ServerSettings.NGROK_CACHE_BYTES_OUT_KEY);
    assertEquals("ngrok_account_byte_limit", ServerSettings.NGROK_CACHE_BYTE_LIMIT_KEY);
    assertEquals("ngrok_account_tcp_connections", ServerSettings.NGROK_CACHE_TCP_CONNECTIONS_KEY);
    assertEquals("ngrok_account_tcp_limit", ServerSettings.NGROK_CACHE_TCP_LIMIT_KEY);
    assertEquals("ngrok_account_fetched_at", ServerSettings.NGROK_CACHE_FETCHED_AT_KEY);
    assertEquals(
        "t-shirt-selected-stingily.ngrok-free.dev",
        ServerSettings.directoryDomainFromStoredValue(
            "https://T-Shirt-Selected-Stingily.ngrok-free.dev/"));
    assertEquals(
        "t-shirt-selected-stingily.ngrok-free.dev",
        ServerSettings.directoryDomainFromStoredValue("t-shirt-selected-stingily.ngrok-free.dev"));
    assertEquals("", ServerSettings.directoryDomainFromStoredValue(""));
    assertEquals("", ServerSettings.directoryDomainFromStoredValue(null));
    assertEquals("", ServerSettings.directoryDomainFromStoredValue("http://bad host"));
  }

  private static void requiredDirectoryDomainFailsClosed() {
    assertEquals(
        "t-shirt-selected-stingily.ngrok-free.dev",
        ServerSettings.requiredDirectoryDomain(
            " https://T-Shirt-Selected-Stingily.ngrok-free.dev/ "));
    for (String invalid : new String[] {"", "  ", null, "http://bad host"}) {
      try {
        ServerSettings.requiredDirectoryDomain(invalid);
        throw new AssertionError("expected invalid domain rejection: " + invalid);
      } catch (IllegalArgumentException expected) {
        // expected
      }
    }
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
