package dev.mbanucu.phonerouter.core.alert;

/**
 * Declared-unavailable email alert stub: selection skips it and direct delivery fails closed until
 * an email transport is implemented.
 */
public final class EmailAlertChannel implements AlertChannel {
  private static final AlertChannelCapabilities CAPABILITIES =
      new AlertChannelCapabilities(
          false, "email delivery is not implemented; channel fails closed");

  @Override
  public AlertChannelKind kind() {
    return AlertChannelKind.EMAIL;
  }

  @Override
  public AlertChannelCapabilities capabilities() {
    return CAPABILITIES;
  }

  @Override
  public void deliver(AlertEvent event) {
    throw new IllegalStateException("email alert channel is unavailable");
  }
}
