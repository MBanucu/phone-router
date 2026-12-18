package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.http.HttpServer;

/** Port, request handler and log sink for LAN directory listeners. */
public record LanDirectoryConfig(int port, HttpServer.Handler handler, ForwarderLog log) {
  private static final int MIN_PORT = 1;
  private static final int MAX_PORT = 65535;

  public LanDirectoryConfig {
    if (port < MIN_PORT || port > MAX_PORT) {
      throw new IllegalArgumentException("port must be between 1 and 65535: " + port);
    }
    if (handler == null) {
      throw new IllegalArgumentException("handler must not be null");
    }
    if (log == null) {
      throw new IllegalArgumentException("log must not be null");
    }
  }
}
