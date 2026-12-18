package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Owns the wired agent protocol services and their deadline sweeps. */
public final class AgentService {
  private static final String PHONE_GADGET = "phone";

  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;
  private final ManifestAdmission admission;
  private final EndpointRegistrar registrar;
  private final ReconnectReconciler reconciler;
  private final LeaseHeartbeat heartbeat;
  private final LeaseExpiry expiry;
  private final AgentCommandChannel commands;

  public AgentService(SqliteEndpointDao endpoints) {
    this(
        endpoints,
        new AgentCommandChannel(endpoints),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        () -> UUID.randomUUID().toString());
  }

  public AgentService(SqliteEndpointDao endpoints, LongSupplier clock, long leaseMillis) {
    this(
        endpoints,
        new AgentCommandChannel(endpoints),
        clock,
        leaseMillis,
        () -> UUID.randomUUID().toString());
  }

  public AgentService(
      SqliteEndpointDao endpoints,
      AgentCommandChannel commands,
      LongSupplier clock,
      long leaseMillis) {
    this(endpoints, commands, clock, leaseMillis, () -> UUID.randomUUID().toString());
  }

  private AgentService(
      SqliteEndpointDao endpoints,
      AgentCommandChannel commands,
      LongSupplier clock,
      long leaseMillis,
      Supplier<String> leaseIds) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.commands = Objects.requireNonNull(commands, "commands");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.admission = new ManifestAdmission(leaseMillis, clock, leaseIds);
    this.registrar = new EndpointRegistrar(endpoints, clock);
    this.reconciler = new ReconnectReconciler(endpoints, clock);
    this.heartbeat = new LeaseHeartbeat(endpoints, leaseMillis, clock);
    this.expiry = new LeaseExpiry(endpoints, clock);
  }

  public SqliteEndpointDao endpoints() {
    return endpoints;
  }

  public LongSupplier clock() {
    return clock;
  }

  public ManifestAdmission admission() {
    return admission;
  }

  public EndpointRegistrar registrar() {
    return registrar;
  }

  public ReconnectReconciler reconciler() {
    return reconciler;
  }

  public LeaseHeartbeat heartbeat() {
    return heartbeat;
  }

  public LeaseExpiry expiry() {
    return expiry;
  }

  public AgentCommandChannel commands() {
    return commands;
  }

  /** Sweeps overdue command deadlines and expired tunnel leases at one tick. */
  public int tick(long now) {
    commands.escalateOverdue(now);
    return expiry.withdrawExpired(now);
  }

  /** Orders a command to the gadget that owns the service's current endpoint. */
  public Optional<AgentCommand> order(String service, CommandType type, long deadline) {
    return endpoints
        .findByService(service)
        .map(endpoint -> commands.order(endpoint.gadget(), service, type, deadline));
  }

  /** Orders a rotate-now command to the gadget that owns the current endpoint. */
  public Optional<AgentCommand> rotateNow(String service, long deadline) {
    return order(service, CommandType.ROTATE_NOW, deadline);
  }

  /** Orders a teardown command to the gadget that owns the current endpoint. */
  public Optional<AgentCommand> teardown(String service, long deadline) {
    return order(service, CommandType.TEARDOWN, deadline);
  }

  /** Orders a revoke command to the gadget that owns the current endpoint. */
  public Optional<AgentCommand> revoke(String service, long deadline) {
    return order(service, CommandType.REVOKE, deadline);
  }

  /** Orders teardown to an agent-owned endpoint, ignoring phone-managed tunnels. */
  public Optional<AgentCommand> teardownAgentOwned(String service, long deadline) {
    return endpoints
        .findByService(service)
        .filter(endpoint -> !PHONE_GADGET.equals(endpoint.gadget()))
        .map(
            endpoint -> commands.order(endpoint.gadget(), service, CommandType.TEARDOWN, deadline));
  }

  /** Orders a command directly to one gadget; used by handover paths with a known owner. */
  public AgentCommand orderForGadget(
      String gadget, String service, CommandType type, long deadline) {
    return commands.order(gadget, service, type, deadline);
  }

  /** Orders revoke to every current endpoint service owned by the gadget. */
  public List<AgentCommand> revokeGadget(String gadget, long deadline) {
    List<AgentCommand> ordered = new ArrayList<>();
    for (Endpoint endpoint : endpoints.findAll()) {
      if (endpoint.gadget().equals(gadget)) {
        ordered.add(commands.order(gadget, endpoint.service(), CommandType.REVOKE, deadline));
      }
    }
    return List.copyOf(ordered);
  }

  public boolean isConnected(String gadget) {
    return commands.isConnected(gadget);
  }
}
