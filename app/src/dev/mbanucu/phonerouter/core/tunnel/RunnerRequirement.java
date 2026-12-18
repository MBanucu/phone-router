package dev.mbanucu.phonerouter.core.tunnel;

import java.util.Optional;

/** What a provider needs to start a tunnel: embedded code, a binary, or the ssh client. */
public record RunnerRequirement(Kind kind, Optional<String> command) {
  public enum Kind {
    EMBEDDED,
    BINARY,
    SSH
  }

  public RunnerRequirement {
    if (kind == null) {
      throw new IllegalArgumentException("kind must not be null");
    }
    if (command == null) {
      throw new IllegalArgumentException("command must not be null");
    }
    if (kind == Kind.BINARY) {
      if (command.isEmpty() || command.get().isBlank()) {
        throw new IllegalArgumentException("command must not be blank for a binary runner");
      }
      command = Optional.of(command.get().strip());
    } else if (command.isPresent()) {
      throw new IllegalArgumentException("command is only valid for a binary runner");
    }
  }

  public static RunnerRequirement embedded() {
    return new RunnerRequirement(Kind.EMBEDDED, Optional.empty());
  }

  public static RunnerRequirement ssh() {
    return new RunnerRequirement(Kind.SSH, Optional.empty());
  }

  public static RunnerRequirement binary(String command) {
    if (command == null) {
      throw new IllegalArgumentException("command must not be null");
    }
    return new RunnerRequirement(Kind.BINARY, Optional.of(command));
  }

  public String describe() {
    return switch (kind) {
      case EMBEDDED -> "embedded";
      case SSH -> "ssh";
      case BINARY -> "binary:" + command.orElseThrow();
    };
  }
}
