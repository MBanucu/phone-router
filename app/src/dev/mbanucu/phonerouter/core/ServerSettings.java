package dev.mbanucu.phonerouter.core;

/** Server settings stored in SharedPreferences. */
public final class ServerSettings {
  public static final String PREFERENCES_NAME = "settings";
  public static final String PORT_KEY = "server_port";
  public static final String BIND_MODE_KEY = "bind_mode";
  public static final String AUTH_TOKEN_HASH_KEY = "auth_token_hash";
  public static final String SERVICE_WAS_RUNNING_KEY = "service_was_running";
  public static final String BOOT_RESTART_ENABLED_KEY = "boot_restart_enabled";
  public static final String KILL_SWITCH_KEY = "kill_switch_engaged";
  public static final String DOMAIN_KEY = "directory_domain";
  public static final String NGROK_USAGE_MONTH_KEY = "ngrok_usage_month";
  public static final String NGROK_USAGE_REQUESTS_KEY = "ngrok_usage_requests";
  public static final String NGROK_USAGE_BYTES_KEY = "ngrok_usage_bytes";
  public static final String NGROK_TOKEN_KEY = "ngrok_access_token";
  public static final String NGROK_OAUTH_ACCESS_TOKEN_KEY = "ngrok_oauth_access_token";
  public static final String NGROK_OAUTH_REFRESH_TOKEN_KEY = "ngrok_oauth_refresh_token";
  public static final String NGROK_OAUTH_EXPIRES_AT_KEY = "ngrok_oauth_expires_at";
  public static final String NGROK_OAUTH_SCOPE_KEY = "ngrok_oauth_scope";
  public static final String QUOTA_SOURCE_KEY = "quota_source";
  public static final String NGROK_CACHE_SOURCE_KEY = "ngrok_account_source";
  public static final String NGROK_CACHE_HTTP_REQUESTS_KEY = "ngrok_account_http_requests";
  public static final String NGROK_CACHE_HTTP_LIMIT_KEY = "ngrok_account_http_limit";
  public static final String NGROK_CACHE_BYTES_OUT_KEY = "ngrok_account_bytes_out";
  public static final String NGROK_CACHE_BYTE_LIMIT_KEY = "ngrok_account_byte_limit";
  public static final String NGROK_CACHE_TCP_CONNECTIONS_KEY = "ngrok_account_tcp_connections";
  public static final String NGROK_CACHE_TCP_LIMIT_KEY = "ngrok_account_tcp_limit";
  public static final String NGROK_CACHE_FETCHED_AT_KEY = "ngrok_account_fetched_at";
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

  /** Normalizes a required domain or URL, failing fast when it is blank or malformed. */
  public static String requiredDirectoryDomain(String rawValue) {
    String domain = directoryDomainFromStoredValue(rawValue);
    if (domain.isEmpty()) {
      throw new IllegalArgumentException("domain must be a valid host or URL: " + rawValue);
    }
    return domain;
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
