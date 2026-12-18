package dev.mbanucu.phonerouter.core;

import java.util.Objects;

/**
 * Android-free restart-on-boot flag. Records whether the user left the directory service running so
 * BOOT_COMPLETED restarts it only after an explicit start and not after an explicit stop.
 */
public final class BootRestart {
  /** Persistence port for the running flag. */
  public interface Store {
    boolean wasRunning();

    void persistRunning(boolean running);
  }

  private final Store store;

  public BootRestart(Store store) {
    this.store = Objects.requireNonNull(store, "store");
  }

  public void recordStarted() {
    store.persistRunning(true);
  }

  public void recordStopped() {
    store.persistRunning(false);
  }

  public boolean shouldRestartOnBoot() {
    return store.wasRunning();
  }
}
