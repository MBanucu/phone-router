package dev.mbanucu.phonerouter.core;

/** Server settings stored in SharedPreferences. */
public final class ServerSettings {
  public static final String PREFERENCES_NAME = "settings";
  public static final String PORT_KEY = "server_port";
  public static final String BIND_MODE_KEY = "bind_mode";
  public static final String AUTH_TOKEN_HASH_KEY = "auth_token_hash";
  public static final String SERVICE_WAS_RUNNING_KEY = "service_was_running";
  public static final String KILL_SWITCH_KEY = "kill_switch_engaged";
  public static final String DOMAIN_KEY = "directory_domain";
  public static final String NGROK_USAGE_MONTH_KEY = "ngrok_usage_month";
  public static final String NGROK_USAGE_REQUESTS_KEY = "ngrok_usage_requests";
  public static final String NGROK_USAGE_BYTES_KEY = "ngrok_usage_bytes";
  public static final int DEFAULT_PORT = 8787;
  public static final BindMode DEFAULT_BIND_MODE = BindMode.LOOPBACK;
  private static final int MIN_PORT = 1;
  private static final int MAX_PORT = 65535;

  /** Network address the HTTP server binds to. */
  public enum BindMode {
    LOOPBACK("loopback", "127.0.0.1"),
    // LAN access comes from per-address dynamic listeners; no mode binds the wildcard.
    LAN("lan", "127.0.0.1"),
    HOTSPOT("hotspot", "127.0.0.1");

    private final String storedValue;
    private final String address;

    BindMode(String storedValue, String address) {
      this.storedValue = storedValue;
      this.address = address;
    }

    public String storedValue() {
      return storedValue;
    }

    public String address() {
      return address;
    }
  }

  private ServerSettings() {}

  public static int portFromStoredValue(int storedPort) {
    if (storedPort < MIN_PORT || storedPort > MAX_PORT) {
      return DEFAULT_PORT;
    }
    return storedPort;
  }

  /** Normalizes a stored domain or URL to its lowercase public host, or empty when invalid. */
  public static String directoryDomainFromStoredValue(String storedValue) {
    if (storedValue == null) {
      return "";
    }
    String stripped = storedValue.strip();
    if (stripped.isEmpty()) {
      return "";
    }
    String candidate = stripped.contains("://") ? stripped : "https://" + stripped;
    try {
      String host = java.net.URI.create(candidate).getHost();
      return host == null ? "" : host.toLowerCase(java.util.Locale.ROOT);
    } catch (IllegalArgumentException error) {
      return "";
    }
  }

  public static BindMode bindModeFromStoredValue(String storedValue) {
    if (storedValue == null) {
      return DEFAULT_BIND_MODE;
    }
    for (BindMode mode : BindMode.values()) {
      if (mode.storedValue.equals(storedValue)) {
        return mode;
      }
    }
    return DEFAULT_BIND_MODE;
  }
}
