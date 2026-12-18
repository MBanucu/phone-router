package dev.mbanucu.phonerouter.core.tunnel;

/** Diagnostics sink for network-change reconnect transitions. */
public interface ReconnectLog {
  void info(String message);

  void warn(String message);

  /** Drops diagnostics, for tests and callers without a log surface. */
  ReconnectLog NONE =
      new ReconnectLog() {
        @Override
        public void info(String message) {}

        @Override
        public void warn(String message) {}
      };
}
