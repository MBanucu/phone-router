package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.lease.LeaseController;
import dev.mbanucu.phonerouter.core.lease.LeaseProviderCatalog;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Owns the wired agent protocol services and their deadline sweeps. */
public final class AgentService {
  private static final String PHONE_GADGET = "phone";

  private static final long DEFAULT_COMMAND_DEADLINE_MILLIS = 15_000L;

  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;
  private final ManifestAdmission admission;
  private final EndpointRegistrar registrar;
  private final ReconnectReconciler reconciler;
  private final LeaseHeartbeat heartbeat;
  private final LeaseExpiry expiry;
  private final AgentCommandChannel commands;
  private final OnDemandLeaseBroker leases;
  private final LeaseController leaseController;
  private final SupervisedMode supervisedMode;
  private final Map<ServiceKey, ProviderStrategy> strategies = new ConcurrentHashMap<>();
  private final Map<String, Long> lastSeenAt = new ConcurrentHashMap<>();

  public AgentService(SqliteEndpointDao endpoints) {
    this(
        endpoints,
        new AgentCommandChannel(endpoints),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        () -> UUID.randomUUID().toString(),
        null);
  }

  public AgentService(SqliteEndpointDao endpoints, LongSupplier clock, long leaseMillis) {
    this(
        endpoints,
        new AgentCommandChannel(endpoints),
        clock,
        leaseMillis,
        () -> UUID.randomUUID().toString(),
        null);
  }

  public AgentService(
      SqliteEndpointDao endpoints,
      LongSupplier clock,
      long leaseMillis,
      ProviderSelector selector) {
    this(
        endpoints,
        new AgentCommandChannel(endpoints),
        clock,
        leaseMillis,
        () -> UUID.randomUUID().toString(),
        selector);
  }

  public AgentService(
      SqliteEndpointDao endpoints,
      AgentCommandChannel commands,
      LongSupplier clock,
      long leaseMillis) {
    this(endpoints, commands, clock, leaseMillis, () -> UUID.randomUUID().toString(), null);
  }

  private AgentService(
      SqliteEndpointDao endpoints,
      AgentCommandChannel commands,
      LongSupplier clock,
      long leaseMillis,
      Supplier<String> leaseIds,
      ProviderSelector selector) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.commands = Objects.requireNonNull(commands, "commands");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.leases = new OnDemandLeaseBroker(clock);
    if (leaseMillis <= 0) {
      throw new IllegalArgumentException("leaseMillis must be positive: " + leaseMillis);
    }
    this.admission = new ManifestAdmission(leaseMillis, clock, leaseIds);
    this.registrar = new EndpointRegistrar(endpoints, clock, leaseMillis);
    this.reconciler = new ReconnectReconciler(endpoints, clock);
    this.heartbeat = new LeaseHeartbeat(endpoints, leaseMillis, clock);
    this.expiry = new LeaseExpiry(endpoints, clock);
    this.leaseController =
        new LeaseController(
            commands,
            selector,
            LeaseProviderCatalog.builtIn(),
            clock,
            leaseMillis,
            DEFAULT_COMMAND_DEADLINE_MILLIS);
    this.supervisedMode = selector == null ? null : new SupervisedMode(commands, selector, clock);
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

  /** On-demand lease broker bound to live agent sockets; never persists leases. */
  public OnDemandLeaseBroker leases() {
    return leases;
  }

  /** Directory-owned lease state machine, provider arming and rotation controller. */
  public LeaseController leaseController() {
    return leaseController;
  }

  /** Admits a manifest and lets the directory arm its provider template and lease state. */
  public AdmissionDecision admit(String gadget, AgentManifest manifest) {
    long currentGeneration =
        endpoints.findByService(manifest.service()).map(Endpoint::generation).orElse(0L);
    AdmissionDecision decision = admission.admit(manifest, currentGeneration);
    if (decision instanceof LeaseIssued issued) {
      return leaseController.admit(gadget, manifest, issued);
    }
    return decision;
  }

  /** Records a registered endpoint in the directory-owned lease state machine. */
  void leaseRegistered(String gadget, Endpoint endpoint) {
    leaseController.registered(gadget, endpoint, clock.getAsLong());
  }

  /** Validates registration ownership/provider arms before mutating the registry. */
  void validateLeaseRegistration(String gadget, String service, TunnelProvider provider) {
    leaseController.validateRegistration(gadget, service, provider);
  }

  /** Reconciles an agent reconnect claim with the lease state machine. */
  void leaseReconciled(String gadget, Endpoint endpoint) {
    leaseController.reconciled(gadget, endpoint, clock.getAsLong());
  }

  /** Applies heartbeat health to the directory-owned lease state machine. */
  void leaseHeartbeat(String gadget, String service, long generation, EndpointHealth health) {
    leaseController.heartbeat(gadget, service, generation, health, clock.getAsLong());
  }

  /** Applies a valid command ACK to the lease state machine. */
  void acknowledge(String gadget, CommandAck ack) {
    long now = clock.getAsLong();
    commands
        .acknowledgeCommand(gadget, ack, now)
        .ifPresent(command -> leaseController.commandAcknowledged(gadget, command, now));
  }

  /** Sweeps lease rotation/expiry, overdue command deadlines and expired tunnel leases. */
  public int tick(long now) {
    leaseController.tick(now);
    for (AgentCommand overdue : commands.escalateOverdue(now)) {
      leaseController.commandEscalated(overdue, now);
    }
    return expiry.withdrawExpired(now);
  }

  /** Retires every directory-owned lease on shutdown. */
  public void shutdown() {
    leaseController.shutdown(clock.getAsLong());
  }

  /**
   * Closes connected agent control sockets so agents reconnect and re-register current endpoints;
   * returns how many connections were asked to reconnect.
   */
  public int requestControlPlaneReconnect() {
    return commands.disconnectAll();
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

  /** Orders a rotate-now command to every agent-owned endpoint for one-tap leak rotation. */
  public List<AgentCommand> rotateAll(long deadline) {
    return orderAgentOwned(CommandType.ROTATE_NOW, deadline);
  }

  /**
   * Orders teardown to every agent-owned endpoint and withdraws its directory endpoint so a kill
   * switch cannot leave a dead tunnel resolvable.
   */
  public List<AgentCommand> teardownAll(long deadline) {
    List<AgentCommand> ordered = orderAgentOwned(CommandType.TEARDOWN, deadline);
    for (AgentCommand command : ordered) {
      endpoints.withdrawByService(command.service());
    }
    return ordered;
  }

  private List<AgentCommand> orderAgentOwned(CommandType type, long deadline) {
    List<AgentCommand> ordered = new ArrayList<>();
    for (Endpoint endpoint : endpoints.findAll()) {
      if (PHONE_GADGET.equals(endpoint.gadget())) {
        continue;
      }
      ordered.add(commands.order(endpoint.gadget(), endpoint.service(), type, deadline));
    }
    return List.copyOf(ordered);
  }

  /** Orders a command directly to one gadget; used by handover paths with a known owner. */
  public AgentCommand orderForGadget(
      String gadget, String service, CommandType type, long deadline) {
    return commands.order(gadget, service, type, deadline);
  }

  /** Remembers the admitted manifest's provider strategy for supervised orders. */
  void rememberStrategy(String gadget, AgentManifest manifest) {
    LeaseController.strategyFor(manifest)
        .ifPresent(
            strategy -> strategies.put(new ServiceKey(gadget, manifest.service()), strategy));
  }

  /**
   * Sends a supervised provider order for the admitted service strategy; empty when no selector is
   * wired, no strategy was admitted, or no provider is viable.
   */
  public Optional<AgentCommand> orderSupervise(String gadget, String service, long deadline) {
    Optional<List<TunnelProvider>> armed = leaseController.providerOrder(gadget, service);
    if (armed.isPresent() && !armed.get().isEmpty()) {
      return Optional.of(commands.supervise(gadget, service, armed.get(), deadline));
    }
    if (supervisedMode == null) {
      return Optional.empty();
    }
    ProviderStrategy strategy = strategies.get(new ServiceKey(gadget, service));
    if (strategy == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(supervisedMode.order(gadget, service, strategy, deadline));
    } catch (IllegalStateException noViableProvider) {
      return Optional.empty();
    }
  }

  /** Orders revoke to every current endpoint service owned by the gadget. */
  public List<AgentCommand> revokeGadget(String gadget, long deadline) {
    List<AgentCommand> ordered = new ArrayList<>();
    for (Endpoint endpoint : endpoints.findAll()) {
      if (endpoint.gadget().equals(gadget)) {
        ordered.add(commands.order(gadget, endpoint.service(), CommandType.REVOKE, deadline));
      }
    }
    leaseController.revokeGadget(gadget, clock.getAsLong());
    return List.copyOf(ordered);
  }

  public boolean isConnected(String gadget) {
    return commands.isConnected(gadget);
  }

  /** Records a live agent connection or protocol message as the gadget's last seen time. */
  public void recordActivity(String gadget) {
    if (gadget == null || gadget.isBlank()) {
      throw new IllegalArgumentException("gadget must not be blank");
    }
    lastSeenAt.put(gadget, clock.getAsLong());
  }

  /** Last recorded agent connection or protocol message time for the gadget, if ever seen. */
  public OptionalLong lastSeen(String gadget) {
    if (gadget == null || gadget.isBlank()) {
      throw new IllegalArgumentException("gadget must not be blank");
    }
    Long seen = lastSeenAt.get(gadget);
    return seen == null ? OptionalLong.empty() : OptionalLong.of(seen);
  }

  private record ServiceKey(String gadget, String service) {}
}
