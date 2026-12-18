package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Phone-to-owner command channel: sends commands over live agent sockets, matches ACKs, and
 * escalates a command that misses its deadline by withdrawing the service endpoint.
 */
public final class AgentCommandChannel {
  /** Delivers one serialized command to a connected agent; the socket disconnects by throwing. */
  @FunctionalInterface
  public interface CommandSink {
    void send(String json) throws IOException;
  }

  private final SqliteEndpointDao endpoints;
  private final Supplier<String> commandIds;
  private final Map<String, CommandSink> sinksByGadget = new HashMap<>();
  private final Map<String, PendingCommand> pending = new LinkedHashMap<>();

  public AgentCommandChannel(SqliteEndpointDao endpoints) {
    this(endpoints, () -> UUID.randomUUID().toString());
  }

  public AgentCommandChannel(SqliteEndpointDao endpoints, Supplier<String> commandIds) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.commandIds = Objects.requireNonNull(commandIds, "commandIds");
  }

  /** Registers the agent socket of a gadget; closing the connection removes it. */
  public Connection connect(String gadget, CommandSink sink) {
    requireText(gadget, "gadget");
    Objects.requireNonNull(sink, "sink");
    Connection connection = new Connection(gadget, sink);
    synchronized (sinksByGadget) {
      sinksByGadget.put(gadget, sink);
    }
    return connection;
  }

  /**
   * Orders a command to the gadget that owns the service. A gadget with no live agent socket cannot
   * ACK, so its command escalates immediately.
   */
  public AgentCommand order(String gadget, String service, CommandType type, long deadline) {
    requireText(gadget, "gadget");
    return send(gadget, new AgentCommand(commandIds.get(), service, type, deadline));
  }

  /** Sends a supervised provider order and deadline; the owner ACKs once it accepts the plan. */
  public AgentCommand supervise(
      String gadget, String service, List<TunnelProvider> providerOrder, long deadline) {
    requireText(gadget, "gadget");
    return send(
        gadget,
        new AgentCommand(
            commandIds.get(), service, CommandType.SUPERVISE, deadline, providerOrder));
  }

  private AgentCommand send(String gadget, AgentCommand command) {
    synchronized (pending) {
      pending.put(command.commandId(), new PendingCommand(gadget, command));
    }
    Optional<CommandSink> sink = sinkFor(gadget);
    if (sink.isEmpty()) {
      escalate(command);
      return command;
    }
    try {
      sink.get().send(command.toJson());
    } catch (IOException e) {
      disconnect(gadget, sink.get());
      escalate(command);
    }
    return command;
  }

  /**
   * Records an ACK from the target gadget before the deadline; false when the command is unknown,
   * names another service, comes from another gadget, or arrives at/after the deadline.
   */
  public boolean acknowledge(String gadget, CommandAck ack, long now) {
    requireText(gadget, "gadget");
    Objects.requireNonNull(ack, "ack");
    synchronized (pending) {
      PendingCommand entry = pending.get(ack.commandId());
      if (entry == null) {
        return false;
      }
      AgentCommand command = entry.command();
      if (!entry.gadget().equals(gadget)
          || !command.service().equals(ack.service())
          || now >= command.deadline()) {
        return false;
      }
      pending.remove(ack.commandId());
      return true;
    }
  }

  /** Escalates every pending command whose deadline has arrived. */
  public List<AgentCommand> escalateOverdue(long now) {
    List<AgentCommand> overdue = new ArrayList<>();
    synchronized (pending) {
      for (PendingCommand entry : pending.values()) {
        AgentCommand command = entry.command();
        if (command.deadline() <= now) {
          overdue.add(command);
        }
      }
      for (AgentCommand command : overdue) {
        pending.remove(command.commandId());
      }
    }
    for (AgentCommand command : overdue) {
      endpoints.withdrawByService(command.service());
    }
    return List.copyOf(overdue);
  }

  boolean isPending(String commandId) {
    synchronized (pending) {
      return pending.containsKey(commandId);
    }
  }

  /** True when the gadget currently has a registered agent socket. */
  public boolean isConnected(String gadget) {
    requireText(gadget, "gadget");
    return sinkFor(gadget).isPresent();
  }

  private Optional<CommandSink> sinkFor(String gadget) {
    synchronized (sinksByGadget) {
      return Optional.ofNullable(sinksByGadget.get(gadget));
    }
  }

  private void disconnect(String gadget, CommandSink sink) {
    synchronized (sinksByGadget) {
      sinksByGadget.remove(gadget, sink);
    }
  }

  private void escalate(AgentCommand command) {
    synchronized (pending) {
      pending.remove(command.commandId());
    }
    endpoints.withdrawByService(command.service());
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }

  private record PendingCommand(String gadget, AgentCommand command) {}

  /** One live agent socket registered for a gadget; closing it removes the sink. */
  public final class Connection implements AutoCloseable {
    private final String gadget;
    private final CommandSink sink;

    private Connection(String gadget, CommandSink sink) {
      this.gadget = gadget;
      this.sink = sink;
    }

    @Override
    public void close() {
      disconnect(gadget, sink);
    }
  }
}
