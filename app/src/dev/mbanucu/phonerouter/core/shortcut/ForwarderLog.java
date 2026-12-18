package dev.mbanucu.phonerouter.core.shortcut;

/** Transition log sink for the LAN forwarder; production wires it to Android Log. */
public interface ForwarderLog {
  void info(String message);

  void warn(String message);
}
