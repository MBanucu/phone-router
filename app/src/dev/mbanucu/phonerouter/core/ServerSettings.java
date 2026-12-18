package dev.mbanucu.phonerouter.core;

/** Server settings stored in SharedPreferences. */
public final class ServerSettings {
  public static final String PREFERENCES_NAME = "settings";
  public static final String PORT_KEY = "server_port";
  public static final int DEFAULT_PORT = 8787;
  private static final int MIN_PORT = 1;
  private static final int MAX_PORT = 65535;

  private ServerSettings() {}

  public static int portFromStoredValue(int storedPort) {
    if (storedPort < MIN_PORT || storedPort > MAX_PORT) {
      return DEFAULT_PORT;
    }
    return storedPort;
  }
}
