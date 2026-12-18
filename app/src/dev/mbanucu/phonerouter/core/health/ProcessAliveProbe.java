package dev.mbanucu.phonerouter.core.health;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** Health probe: the process id still has a /proc entry. Android and Termux are Linux. */
public final class ProcessAliveProbe implements HealthProbe {
  private final HealthProbeCapabilities capabilities;

  public ProcessAliveProbe() {
    this(DEFAULT_TIMEOUT);
  }

  public ProcessAliveProbe(Duration timeout) {
    capabilities =
        new HealthProbeCapabilities(ProbeTargetType.PROCESS, timeout, "process id exists in /proc");
  }

  @Override
  public HealthProbeKind kind() {
    return HealthProbeKind.PROCESS_ALIVE;
  }

  @Override
  public HealthProbeCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public ProbeResult probe(HealthTarget target) {
    ProcessTarget processTarget = HealthProbe.requireTarget(target, ProcessTarget.class);
    Path processPath = Path.of("/proc", Long.toString(processTarget.processId()));
    if (Files.isDirectory(processPath)) {
      return ProbeResult.pass("process alive: " + processTarget.processId());
    }
    return ProbeResult.fail("process not found: " + processTarget.processId());
  }
}
