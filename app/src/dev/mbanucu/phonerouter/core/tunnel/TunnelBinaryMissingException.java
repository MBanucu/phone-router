package dev.mbanucu.phonerouter.core.tunnel;

/** Thrown when a tunnel runner's client binary is not installed or not executable. */
public final class TunnelBinaryMissingException extends RuntimeException {
  private final String command;

  public TunnelBinaryMissingException(String command, String installHint) {
    super(
        command + " binary is not available (not installed or not executable). " + installHint,
        null);
    this.command = command;
  }

  public String command() {
    return command;
  }
}
