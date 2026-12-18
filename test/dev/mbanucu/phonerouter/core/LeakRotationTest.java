package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.alert.AlertType;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for the one-tap leak rotation orchestration. */
public final class LeakRotationTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) {
    rotatesManagedAndAgentServicesAndRecordsAuditAndAlert();
    noTargetsStillAlertsWithoutServiceAudits();
    System.out.println("PASS LeakRotationTest");
  }

  private static void rotatesManagedAndAgentServicesAndRecordsAuditAndAlert() {
    AtomicLong deadlineSeen = new AtomicLong();
    Recorder recorder = new Recorder();
    LeakRotation rotation =
        new LeakRotation(
            new LeakRotation.Targets() {
              @Override
              public List<String> rotateManagedTunnels(long now) {
                return List.of("herdr", "notes");
              }

              @Override
              public List<String> rotateAgentEndpoints(long deadline) {
                deadlineSeen.set(deadline);
                return List.of("mail");
              }
            },
            recorder);

    LeakRotation.Result result = rotation.rotateAll(NOW, NOW + 15_000L);

    assertEquals(List.of("herdr", "notes"), result.rotatedManaged());
    assertEquals(List.of("mail"), result.rotatedAgents());
    assertEquals(NOW + 15_000L, deadlineSeen.get());
    assertEquals(3, recorder.audits.size());
    assertAudit(recorder.audits.get(0), "herdr");
    assertAudit(recorder.audits.get(1), "notes");
    assertAudit(recorder.audits.get(2), "mail");
    assertEquals(1, recorder.alerts.size());
    AlertEvent alert = recorder.alerts.get(0);
    assertEquals(AlertType.LEAK, alert.type());
    assertEquals("directory", alert.service());
    assertEquals("leak-rotate-all", alert.reason());
    assertEquals(NOW, alert.occurredAt());
  }

  private static void noTargetsStillAlertsWithoutServiceAudits() {
    Recorder recorder = new Recorder();
    LeakRotation rotation =
        new LeakRotation(
            new LeakRotation.Targets() {
              @Override
              public List<String> rotateManagedTunnels(long now) {
                return List.of();
              }

              @Override
              public List<String> rotateAgentEndpoints(long deadline) {
                return List.of();
              }
            },
            recorder);

    LeakRotation.Result result = rotation.rotateAll(NOW, NOW + 15_000L);

    assertEquals(List.of(), result.rotatedManaged());
    assertEquals(List.of(), result.rotatedAgents());
    assertEquals(0, recorder.audits.size());
    assertEquals(1, recorder.alerts.size());
    assertEquals("leak-rotate-all", recorder.alerts.get(0).reason());
  }

  private static void assertAudit(Audit audit, String service) {
    assertEquals(NOW, audit.now);
    assertEquals(AuditAction.ROTATE_ALL, audit.action);
    assertEquals(service, audit.service);
    assertEquals("leak-suspected", audit.reason);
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
