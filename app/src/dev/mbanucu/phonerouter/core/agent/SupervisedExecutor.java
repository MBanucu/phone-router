package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Stub agent-side executor for supervised orders: walks the phone's provider order, fails over on a
 * spawn error, and stops when the deadline has passed.
 */
public final class SupervisedExecutor {
  private final LongSupplier clock;

  public SupervisedExecutor(LongSupplier clock) {
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  public TunnelProvider execute(AgentCommand command, ProviderLauncher launcher) {
    if (command == null) {
      throw new IllegalArgumentException("command must not be null");
    }
    if (command.type() != CommandType.SUPERVISE) {
      throw new IllegalArgumentException(
          "command must be supervise: " + command.type().wireValue());
    }
    if (launcher == null) {
      throw new IllegalArgumentException("launcher must not be null");
    }
    List<String> failures = new ArrayList<>();
    for (TunnelProvider provider : command.providerOrder()) {
      if (clock.getAsLong() >= command.deadline()) {
        throw deadlinePassed(command);
      }
      try {
        launcher.launch(provider);
        return provider;
      } catch (RuntimeException error) {
        failures.add(provider.wireValue() + ": " + failureMessage(error));
      }
    }
    throw new SupervisedOrderException(
        "no supervise provider started for "
            + command.service()
            + " in order "
            + command.providerOrder().stream().map(TunnelProvider::wireValue).toList()
            + ": "
            + String.join("; ", failures));
  }

  private static SupervisedOrderException deadlinePassed(AgentCommand command) {
    return new SupervisedOrderException(
        "supervise deadline passed for " + command.service() + " at " + command.deadline());
  }

  private static String failureMessage(RuntimeException error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
  }
}
