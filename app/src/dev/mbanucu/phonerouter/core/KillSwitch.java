package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Persisted kill switch: engages before any side effect, stops phone-managed tunnels, signals
 * agents to tear down, stops directory listeners, and records audit plus alert events. The flag
 * blocks boot restart and explicit starts until the user re-enables the directory.
 */
public final class KillSwitch {
  /** Persistence port for the engaged flag. */
  public interface Store {
    boolean isEngaged();

    void persistEngaged(boolean engaged);
  }

  /** Side effects performed when the kill switch engages. */
  public interface Operations {
    List<String> stopTunnels();

    List<String> teardownAgents(long deadline);

    void stopDirectoryListeners();
  }

  /** Services stopped and agent services signalled by one engage call. */
  public record Outcome(
      boolean alreadyEngaged, List<String> stoppedTunnels, List<String> teardownServices) {
    public Outcome {
      stoppedTunnels = List.copyOf(Objects.requireNonNull(stoppedTunnels, "stoppedTunnels"));
      teardownServices = List.copyOf(Objects.requireNonNull(teardownServices, "teardownServices"));
    }
  }

  private final Store store;
  private final Operations operations;
  private final ControlRecorder recorder;
  private final LongSupplier clock;
  private final long commandDeadlineMillis;

  public KillSwitch(
      Store store,
      Operations operations,
      ControlRecorder recorder,
      LongSupplier clock,
      long commandDeadlineMillis) {
    this.store = Objects.requireNonNull(store, "store");
    this.operations = Objects.requireNonNull(operations, "operations");
    this.recorder = Objects.requireNonNull(recorder, "recorder");
    this.clock = Objects.requireNonNull(clock, "clock");
    if (commandDeadlineMillis <= 0) {
      throw new IllegalArgumentException(
          "commandDeadlineMillis must be positive: " + commandDeadlineMillis);
    }
    this.commandDeadlineMillis = commandDeadlineMillis;
  }

  /** True when the kill switch is persisted as engaged. */
  public boolean isEngaged() {
    return store.isEngaged();
  }

  /**
   * Persists the engaged flag first, then stops managed tunnels, orders agent teardown, stops
   * directory listeners, and records audit and alert events. A side-effect failure still stops the
   * remaining paths and records the event before rethrowing.
   */
  public synchronized Outcome engage() {
    if (store.isEngaged()) {
      return new Outcome(true, List.of(), List.of());
    }
    store.persistEngaged(true);
    long now = clock.getAsLong();
    RuntimeException failure = null;
    List<String> stopped = List.of();
    List<String> teardown = List.of();
    try {
      stopped = copyServices(operations.stopTunnels());
    } catch (RuntimeException error) {
      failure = error;
    }
    try {
      teardown = copyServices(operations.teardownAgents(now + commandDeadlineMillis));
    } catch (RuntimeException error) {
      failure = appendFailure(failure, error);
    }
    try {
      operations.stopDirectoryListeners();
    } catch (RuntimeException error) {
      failure = appendFailure(failure, error);
    }
    recordEngaged(now, stopped, teardown);
    if (failure != null) {
      throw failure;
    }
    return new Outcome(false, stopped, teardown);
  }

  /** Clears the persisted flag after the directory starts again; false when it was not engaged. */
  public synchronized boolean reenable() {
    if (!store.isEngaged()) {
      return false;
    }
    store.persistEngaged(false);
    long now = clock.getAsLong();
    recorder.recordAudit(now, AuditAction.REENABLE, "directory", "user-reenabled");
    recorder.fireAlert(AlertEvent.rotation("directory", now, "kill-switch-reenabled"));
    return true;
  }

  /** Boot restart is allowed only when the service was left running and the kill switch is off. */
  public static boolean shouldRestartOnBoot(Store store, BootRestart restart) {
    Objects.requireNonNull(store, "store");
    Objects.requireNonNull(restart, "restart");
    return !store.isEngaged() && restart.shouldRestartOnBoot();
  }

  private void recordEngaged(long now, List<String> stopped, List<String> teardown) {
    Set<String> affected = new LinkedHashSet<>(stopped);
    affected.addAll(teardown);
    if (affected.isEmpty()) {
      recorder.recordAudit(now, AuditAction.KILL_SWITCH, "directory", "kill-switch");
    } else {
      for (String service : affected) {
        recorder.recordAudit(now, AuditAction.KILL_SWITCH, service, "kill-switch");
      }
    }
    recorder.fireAlert(AlertEvent.leak("directory", now, "kill-switch-engaged"));
  }

  private static List<String> copyServices(List<String> services) {
    if (services == null) {
      throw new IllegalStateException("kill switch operation returned no services");
    }
    return List.copyOf(services);
  }

  private static RuntimeException appendFailure(RuntimeException first, RuntimeException next) {
    if (first == null) {
      return next;
    }
    first.addSuppressed(next);
    return first;
  }
}
