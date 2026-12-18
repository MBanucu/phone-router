package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.tunnel.ProviderSelection;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Phone side of supervised mode: resolves viable provider order and sends it with a deadline. */
public final class SupervisedMode {
  private final AgentCommandChannel commands;
  private final ProviderSelector selector;
  private final LongSupplier clock;

  public SupervisedMode(
      AgentCommandChannel commands, ProviderSelector selector, LongSupplier clock) {
    this.commands = Objects.requireNonNull(commands, "commands");
    this.selector = Objects.requireNonNull(selector, "selector");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /** Selects the viable provider order for the strategy and sends it as a supervise command. */
  public AgentCommand order(
      String gadget, String service, ProviderStrategy strategy, long deadline) {
    ProviderSelection selection = selector.select(service, strategy, clock.getAsLong());
    if (selection.viableProviders().isEmpty()) {
      throw new IllegalStateException(
          "no viable tunnel provider for " + service + ": " + selection.reason());
    }
    return commands.supervise(gadget, service, selection.viableProviders(), deadline);
  }
}
