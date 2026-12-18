package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.alert.AlertType;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import java.util.ArrayList;
import java.util.List;

/** JVM tests for the persisted kill switch, its actions, audit/alert events and re-enable. */
public final class KillSwitchTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long COMMAND_DEADLINE = 15_000L;

  public static void main(String[] args) {
    engagePersistsStopsTunnelsTearsDownAgentsStopsListenersAndRecords();
    secondEngageIsIdempotent();
    reenableClearsPersistedFlagAndRecords();
    persistenceFailureRunsNoSideEffects();
    operationFailureStillStopsListenersAndRecords();
    bootRestartRequiresRunningAndNotKilled();
    System.out.println("PASS KillSwitchTest");
  }

  private static void engagePersistsStopsTunnelsTearsDownAgentsStopsListenersAndRecords() {
    Harness harness = new Harness();

    KillSwitch.Outcome outcome = harness.killSwitch.engage();

    assertEquals(false, outcome.alreadyEngaged());
    assertEquals(List.of("herdr"), outcome.stoppedTunnels());
    assertEquals(List.of("mail"), outcome.teardownServices());
    assertEquals(true, harness.store.engaged);
    assertEquals(
        List.of("persist:true", "stopTunnels", "teardownAgents", "stopDirectoryListeners"),
        harness.events);
    assertEquals(NOW + COMMAND_DEADLINE, harness.operations.deadline);
    assertEquals(2, harness.recorder.audits.size());
    assertEquals(AuditAction.KILL_SWITCH, harness.recorder.audits.get(0).action);
    assertEquals("herdr", harness.recorder.audits.get(0).service);
    assertEquals("kill-switch", harness.recorder.audits.get(0).reason);
    assertEquals("mail", harness.recorder.audits.get(1).service);
    assertEquals(1, harness.recorder.alerts.size());
    AlertEvent alert = harness.recorder.alerts.get(0);
    assertEquals(AlertType.LEAK, alert.type());
    assertEquals("directory", alert.service());
    assertEquals("kill-switch-engaged", alert.reason());
  }

  private static void secondEngageIsIdempotent() {
    Harness harness = new Harness();
    harness.killSwitch.engage();
    int events = harness.events.size();
    int audits = harness.recorder.audits.size();
    int alerts = harness.recorder.alerts.size();

    KillSwitch.Outcome second = harness.killSwitch.engage();

    assertEquals(true, second.alreadyEngaged());
    assertEquals(List.of(), second.stoppedTunnels());
    assertEquals(List.of(), second.teardownServices());
    assertEquals(events, harness.events.size());
    assertEquals(audits, harness.recorder.audits.size());
    assertEquals(alerts, harness.recorder.alerts.size());
  }

  private static void reenableClearsPersistedFlagAndRecords() {
    Harness harness = new Harness();
    harness.killSwitch.engage();

    boolean reenabled = harness.killSwitch.reenable();

    assertEquals(true, reenabled);
    assertEquals(false, harness.store.engaged);
    assertEquals(false, harness.killSwitch.isEngaged());
    Audit audit = harness.recorder.audits.get(harness.recorder.audits.size() - 1);
    assertEquals(AuditAction.REENABLE, audit.action);
    assertEquals("directory", audit.service);
    assertEquals("user-reenabled", audit.reason);
    AlertEvent alert = harness.recorder.alerts.get(harness.recorder.alerts.size() - 1);
    assertEquals(AlertType.ROTATION, alert.type());
    assertEquals("kill-switch-reenabled", alert.reason());
    int audits = harness.recorder.audits.size();
    assertEquals(false, harness.killSwitch.reenable());
    assertEquals(audits, harness.recorder.audits.size());
  }

  private static void persistenceFailureRunsNoSideEffects() {
    Harness harness = new Harness();
    harness.store.failWrites = true;

    try {
      harness.killSwitch.engage();
      throw new AssertionError("expected persistence failure");
    } catch (IllegalStateException expected) {
      // expected
    }

    assertEquals(false, harness.store.engaged);
    assertEquals(List.of("persist:true"), harness.events);
    assertEquals(0, harness.recorder.audits.size());
    assertEquals(0, harness.recorder.alerts.size());
  }

  private static void operationFailureStillStopsListenersAndRecords() {
    Harness harness = new Harness();
    harness.operations.failStopTunnels = true;

    try {
      harness.killSwitch.engage();
      throw new AssertionError("expected operation failure");
    } catch (IllegalStateException expected) {
      // expected
    }

    assertEquals(true, harness.store.engaged);
    assertEquals(true, harness.operations.stoppedListeners);
    assertEquals(true, harness.events.contains("stopDirectoryListeners"));
    assertEquals(1, harness.recorder.alerts.size());
  }

  private static void bootRestartRequiresRunningAndNotKilled() {
    Harness harness = new Harness();
    BootRestart.Store runningStore =
        new BootRestart.Store() {
          boolean running = true;

          @Override
          public boolean wasRunning() {
            return running;
          }

          @Override
          public void persistRunning(boolean running) {
            this.running = running;
          }
        };
    BootRestart restart = new BootRestart(runningStore);

    assertEquals(true, KillSwitch.shouldRestartOnBoot(harness.store, restart));
    harness.killSwitch.engage();
    assertEquals(false, KillSwitch.shouldRestartOnBoot(harness.store, restart));
    harness.killSwitch.reenable();
    assertEquals(true, KillSwitch.shouldRestartOnBoot(harness.store, restart));
    restart.recordStopped();
    assertEquals(false, KillSwitch.shouldRestartOnBoot(harness.store, restart));
  }

  private static final class Harness {
    final List<String> events = new ArrayList<>();
    final MemoryStore store = new MemoryStore(events);
    final Operations operations = new Operations(events);
    final Recorder recorder = new Recorder();
    final KillSwitch killSwitch =
        new KillSwitch(store, operations, recorder, () -> NOW, COMMAND_DEADLINE);
  }

  private static final class MemoryStore implements KillSwitch.Store {
    private final List<String> events;
    boolean engaged;
    boolean failWrites;

    MemoryStore(List<String> events) {
      this.events = events;
    }

    @Override
    public boolean isEngaged() {
      return engaged;
    }

    @Override
    public void persistEngaged(boolean engaged) {
      events.add("persist:" + engaged);
      if (failWrites) {
        throw new IllegalStateException("failed to persist kill switch flag");
      }
      this.engaged = engaged;
    }
  }

  private static final class Operations implements KillSwitch.Operations {
    private final List<String> events;
    boolean failStopTunnels;
    boolean stoppedListeners;
    long deadline = -1L;

    Operations(List<String> events) {
      this.events = events;
    }

    @Override
    public List<String> stopTunnels() {
      events.add("stopTunnels");
      if (failStopTunnels) {
        throw new IllegalStateException("stop tunnels failed");
      }
      return List.of("herdr");
    }

    @Override
    public List<String> teardownAgents(long deadline) {
      events.add("teardownAgents");
      this.deadline = deadline;
      return List.of("mail");
    }

    @Override
    public void stopDirectoryListeners() {
      events.add("stopDirectoryListeners");
      stoppedListeners = true;
    }
  }

  private static final class Recorder implements ControlRecorder {
    final List<Audit> audits = new ArrayList<>();
    final List<AlertEvent> alerts = new ArrayList<>();

    @Override
    public void recordAudit(long now, AuditAction action, String service, String reason) {
      audits.add(new Audit(now, action, service, reason));
    }

    @Override
    public void fireAlert(AlertEvent event) {
      alerts.add(event);
    }
  }

  private record Audit(long now, AuditAction action, String service, String reason) {}

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
