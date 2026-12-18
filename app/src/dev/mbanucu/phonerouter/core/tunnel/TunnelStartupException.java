package dev.mbanucu.phonerouter.core.tunnel;

/** Thrown when a tunnel client exits or stalls before publishing its endpoint. */
public final class TunnelStartupException extends RuntimeException {
  public TunnelStartupException(String message) {
    super(message);
  }

  public TunnelStartupException(String message, Throwable cause) {
    super(message, cause);
  }
}
