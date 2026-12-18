package dev.mbanucu.phonerouter.core.tunnel;

import java.time.Duration;
import java.util.List;

/** Command and restart policy for one supervised tunnel binary. */
public record ProcessRunnerConfig(List<String> command, int maxRestarts, Duration restartDelay) {

  public ProcessRunnerConfig {
    if (command == null || command.isEmpty()) {
      throw new IllegalArgumentException("command must not be empty");
    }
    for (String part : command) {
      if (part == null || part.isBlank()) {
        throw new IllegalArgumentException("command parts must not be blank");
      }
    }
    command = List.copyOf(command);
    if (maxRestarts < 0) {
      throw new IllegalArgumentException("maxRestarts must not be negative: " + maxRestarts);
    }
    if (restartDelay == null) {
      throw new IllegalArgumentException("restartDelay must not be null");
    }
    if (restartDelay.isNegative()) {
      throw new IllegalArgumentException("restartDelay must not be negative: " + restartDelay);
    }
  }
}
