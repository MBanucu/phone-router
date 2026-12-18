package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One-tap leak rotation: rotates every managed tunnel and signals every agent-owned service to
 * rotate, then audits each affected service and raises one critical leak alert for the directory.
 */
public final class LeakRotation {
  /** Production targets for leak rotation. */
  public interface Targets {
    List<String> rotateManagedTunnels(long now);

    List<String> rotateAgentEndpoints(long deadline);
  }

  /** Services rotated by one leak-rotation pass. */
  public record Result(List<String> rotatedManaged, List<String> rotatedAgents) {
    public Result {
      rotatedManaged = List.copyOf(Objects.requireNonNull(rotatedManaged, "rotatedManaged"));
      rotatedAgents = List.copyOf(Objects.requireNonNull(rotatedAgents, "rotatedAgents"));
    }
  }

  private final Targets targets;
  private final ControlRecorder recorder;

  public LeakRotation(Targets targets, ControlRecorder recorder) {
    this.targets = Objects.requireNonNull(targets, "targets");
    this.recorder = Objects.requireNonNull(recorder, "recorder");
  }

  /** Rotates managed tunnels now and orders agent rotations before {@code deadline}. */
  public Result rotateAll(long now, long deadline) {
    List<String> managed = copyServices(targets.rotateManagedTunnels(now));
    List<String> agents = copyServices(targets.rotateAgentEndpoints(deadline));
    Set<String> affected = new LinkedHashSet<>(managed);
    affected.addAll(agents);
    for (String service : affected) {
      recorder.recordAudit(now, AuditAction.ROTATE_ALL, service, "leak-suspected");
    }
    recorder.fireAlert(AlertEvent.leak("directory", now, "leak-rotate-all"));
    return new Result(managed, agents);
  }

  private static List<String> copyServices(List<String> services) {
    if (services == null) {
      throw new IllegalArgumentException("rotated services must not be null");
    }
    return List.copyOf(services);
  }
}
