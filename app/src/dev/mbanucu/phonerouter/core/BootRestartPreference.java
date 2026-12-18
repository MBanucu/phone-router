package dev.mbanucu.phonerouter.core;

import java.util.Objects;

/**
 * Android-free user preference that gates boot restart. It defaults to enabled so an explicitly
 * started service restarts after boot until the user turns the switch off.
 */
public final class BootRestartPreference {
  /** Persistence port for the boot restart enabled flag. */
  public interface Store {
    boolean isEnabled();

    void persistEnabled(boolean enabled);
  }

  private final Store store;

  public BootRestartPreference(Store store) {
    this.store = Objects.requireNonNull(store, "store");
  }

  public boolean isEnabled() {
    return store.isEnabled();
  }

  public void setEnabled(boolean enabled) {
    store.persistEnabled(enabled);
  }
}
