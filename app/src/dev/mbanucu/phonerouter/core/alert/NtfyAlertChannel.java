package dev.mbanucu.phonerouter.core.alert;

/**
 * Declared-unavailable ntfy alert stub: selection skips it and direct delivery fails closed until
 * an ntfy transport is implemented.
 */
public final class NtfyAlertChannel implements AlertChannel {
  private static final AlertChannelCapabilities CAPABILITIES =
      new AlertChannelCapabilities(false, "ntfy delivery is not implemented; channel fails closed");

  @Override
  public AlertChannelKind kind() {
    return AlertChannelKind.NTFY;
  }

  @Override
  public AlertChannelCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public void deliver(AlertEvent event) {
    throw new IllegalStateException("ntfy alert channel is unavailable");
  }
}
