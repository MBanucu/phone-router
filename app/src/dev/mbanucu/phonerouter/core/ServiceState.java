package dev.mbanucu.phonerouter.core;

/** Android-free state and notification text for RouterService. */
public final class ServiceState {
  public static final String ACTION_START = "dev.mbanucu.phonerouter.action.START";
  public static final String ACTION_STOP = "dev.mbanucu.phonerouter.action.STOP";
  public static final String ACTION_KILL = "dev.mbanucu.phonerouter.action.KILL";
  public static final String ACTION_REENABLE = "dev.mbanucu.phonerouter.action.REENABLE";
  public static final String CHANNEL_ID = "phone_router_service";
  public static final int NOTIFICATION_ID = 1;

  private boolean running;

  public boolean isRunning() {
    return running;
  }

  public void start() {
    running = true;
  }

  public void stop() {
    running = false;
  }

  public String title() {
    return "phone-router";
  }

  public String text() {
    return running ? "Directory is running" : "Directory is stopped";
  }

  public boolean startEnabled() {
    return !running;
  }

  public boolean stopEnabled() {
    return running;
  }

  public String stopActionLabel() {
    return "Stop";
  }
}
