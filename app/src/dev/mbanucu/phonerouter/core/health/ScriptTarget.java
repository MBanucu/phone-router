package dev.mbanucu.phonerouter.core.health;

import java.util.List;

/** Custom script target for the exit-code probe. */
public record ScriptTarget(String service, List<String> command, int expectedExitCode)
    implements HealthTarget {

  public ScriptTarget {
    service = HealthTarget.requireService(service);
    if (command == null) {
      throw new IllegalArgumentException("command must not be null");
    }
    if (command.isEmpty()) {
      throw new IllegalArgumentException("command must not be empty");
    }
    for (String part : command) {
      if (part == null || part.isBlank()) {
        throw new IllegalArgumentException("command must not contain blank parts");
      }
    }
    command = List.copyOf(command);
  }

  public static ScriptTarget exitZero(String service, List<String> command) {
    return new ScriptTarget(service, command, 0);
  }

  @Override
  public ProbeTargetType targetType() {
    return ProbeTargetType.SCRIPT;
  }
}
