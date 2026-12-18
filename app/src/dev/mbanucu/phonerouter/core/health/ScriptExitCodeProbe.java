package dev.mbanucu.phonerouter.core.health;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Health probe: a custom script exits with the expected exit code within the timeout. */
public final class ScriptExitCodeProbe implements HealthProbe {
  private final HealthProbeCapabilities capabilities;

  public ScriptExitCodeProbe() {
    this(DEFAULT_TIMEOUT);
  }

  public ScriptExitCodeProbe(Duration timeout) {
    capabilities =
        new HealthProbeCapabilities(
            ProbeTargetType.SCRIPT, timeout, "custom script exits with expected code");
  }

  @Override
  public HealthProbeKind kind() {
    return HealthProbeKind.SCRIPT;
  }

  @Override
  public HealthProbeCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public ProbeResult probe(HealthTarget target) {
    ScriptTarget scriptTarget = HealthProbe.requireTarget(target, ScriptTarget.class);
    Process process;
    try {
      process = start(scriptTarget);
    } catch (IOException error) {
      return ProbeResult.fail("script failed to start: " + HealthProbe.errorDetail(error));
    }
    try {
      boolean exited =
          process.waitFor(HealthProbe.timeoutMillis(capabilities.timeout()), TimeUnit.MILLISECONDS);

      if (!exited) {
        process.destroyForcibly();
        return ProbeResult.fail("script timed out after " + capabilities.timeout());
      }
      int exitCode = process.exitValue();
      if (exitCode == scriptTarget.expectedExitCode()) {
        return ProbeResult.pass("exit code " + exitCode);
      }
      return ProbeResult.fail(
          "exit code " + exitCode + ", expected " + scriptTarget.expectedExitCode());
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      process.destroyForcibly();
      return ProbeResult.fail("script interrupted");
    }
  }

  private static Process start(ScriptTarget target) throws IOException {
    return new ProcessBuilder(target.command())
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .start();
  }
}
