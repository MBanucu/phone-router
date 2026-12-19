package dev.mbanucu.phonerouter.core.lease;

import dev.mbanucu.phonerouter.core.agent.AdmissionDecision;
import dev.mbanucu.phonerouter.core.agent.AgentCommand;
import dev.mbanucu.phonerouter.core.agent.AgentCommandChannel;
import dev.mbanucu.phonerouter.core.agent.AgentManifest;
import dev.mbanucu.phonerouter.core.agent.CommandType;
import dev.mbanucu.phonerouter.core.agent.LeaseIssued;
import dev.mbanucu.phonerouter.core.agent.TunnelLease;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.ProviderConstraints;
import dev.mbanucu.phonerouter.core.tunnel.ProviderLifetimeTable;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelection;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.ProviderStrategy;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Directory-owned endpoint lease controller: selects and arms provider templates, drives one lease
 * state machine per generation, schedules rotation, records ACKs and retires draining, expired,
 * revoked or shut-down leases. Agents execute the commands and report registrations and health.
 */
public final class LeaseController {
  private static final Logger LOGGER = Logger.getLogger(LeaseController.class.getName());

  private final AgentCommandChannel commands;
  private final ProviderSelector selector;
  private final LeaseProviderCatalog catalog;
  private final LongSupplier clock;
  private final long leaseMillis;
  private final long commandTimeoutMillis;

  private final Object lock = new Object();
  private final Map<String, Map<Long, LeaseRecord>> leasesByService = new LinkedHashMap<>();
  private final Map<String, ProviderStrategy> strategiesByLease = new LinkedHashMap<>();
  private final Map<String, PendingCommand> pendingByService = new LinkedHashMap<>();
  private final Set<String> reservedRotations = new LinkedHashSet<>();
  private final List<LeaseRecord> transitionLog = new ArrayList<>();

  public LeaseController(
      AgentCommandChannel commands,
      ProviderSelector selector,
      LeaseProviderCatalog catalog,
      LongSupplier clock,
      long leaseMillis,
      long commandTimeoutMillis) {
    this.commands = Objects.requireNonNull(commands, "commands");
    this.selector = selector;
    this.catalog = Objects.requireNonNull(catalog, "catalog");
    this.clock = Objects.requireNonNull(clock, "clock");
    if (leaseMillis <= 0) {
      throw new IllegalArgumentException("leaseMillis must be positive: " + leaseMillis);
    }
    if (commandTimeoutMillis <= 0) {
      throw new IllegalArgumentException(
          "commandTimeoutMillis must be positive: " + commandTimeoutMillis);
    }
    this.leaseMillis = leaseMillis;
    this.commandTimeoutMillis = commandTimeoutMillis;
  }

  /** Arms the provider template/order for an admitted manifest and starts its lease record. */
  public AdmissionDecision admit(String gadget, AgentManifest manifest, LeaseIssued issued) {
    requireText(gadget, "gadget");
    Objects.requireNonNull(manifest, "manifest");
    Objects.requireNonNull(issued, "issued");
    long now = clock.getAsLong();
    Optional<ProviderStrategy> strategy = strategyFor(manifest);
    List<ProviderTemplate> templates = List.of();
    List<TunnelProvider> armedProviders = List.of();
    if (selector != null && strategy.isPresent()) {
      ProviderSelection selection = selector.select(manifest.service(), strategy.get(), now);
      List<ProviderTemplate> armed =
          catalog.arm(selection.viableProviders(), strategy.get().constraints().protocol());
      if (!armed.isEmpty()) {
        templates = armed;
        armedProviders = armed.stream().map(ProviderTemplate::provider).toList();
      }
    }
    boolean directoryRotation = !templates.isEmpty();
    TunnelLease armedLease = issued.lease().withArmed(armedProviders, templates, directoryRotation);
    long rotateAt = rotateAt(now, armedProviders, templates, armedLease.rotateBy());
    LeaseRecord record =
        new LeaseRecord(
            manifest.service(),
            gadget,
            armedLease.generation(),
            LeaseState.STARTED,
            firstProvider(armedProviders, manifest),
            Optional.empty(),
            EndpointHealth.UNKNOWN,
            armedProviders,
            now,
            now,
            armedLease.rotateBy(),
            armedLease.rotateBy(),
            rotateAt,
            directoryRotation);
    synchronized (lock) {
      recordInitial(record);
      strategy.ifPresent(
          value -> strategiesByLease.put(leaseKey(gadget, manifest.service()), value));
    }
    return new LeaseIssued(armedLease);
  }

  /** Validates a registration before it mutates the registry, failing closed on ownership/arms. */
  public void validateRegistration(String gadget, String service, TunnelProvider provider) {
    requireText(gadget, "gadget");
    requireText(service, "service");
    Objects.requireNonNull(provider, "provider");
    synchronized (lock) {
      Optional<LeaseRecord> latest = latest(service);
      if (latest.isPresent()) {
        LeaseRecord record = latest.get();
        if (!record.gadget().equals(gadget)) {
          throw new IllegalStateException("service " + service + " is owned by another gadget");
        }
        if (record.directoryControlled() && !record.providerOrder().contains(provider)) {
          throw new IllegalArgumentException(
              "provider is not armed for " + service + ": " + provider);
        }
      }
    }
  }

  /**
   * Records a registered endpoint after the registry exposed it to resolvers and advances the lease
   * state machine; a newer generation drains the old one and an unarmed provider fails shut.
   */
  public LeaseRecord registered(String gadget, Endpoint stored, long now) {
    requireText(gadget, "gadget");
    Objects.requireNonNull(stored, "stored");
    synchronized (lock) {
      LeaseRecord latest = latest(stored.service()).orElse(null);
      if (latest != null) {
        if (!latest.gadget().equals(gadget)) {
          throw new IllegalStateException(
              "service " + stored.service() + " is owned by another gadget");
        }
        if (stored.generation() < latest.generation()) {
          throw new IllegalStateException(
              "stale lease generation " + stored.generation() + " for " + stored.service());
        }
        if (stored.generation() == latest.generation()) {
          if (latest.state() != LeaseState.STARTED) {
            throw new IllegalStateException(
                "duplicate or stale registration for " + stored.service());
          }
          if (latest.directoryControlled() && !latest.providerOrder().contains(stored.provider())) {
            throw new IllegalArgumentException(
                "provider is not armed for " + stored.service() + ": " + stored.provider());
          }
          LeaseRecord updated =
              latest.withEndpoint(
                  stored.provider(),
                  stored.endpoint(),
                  stored.health(),
                  now,
                  stored.leaseExpiresAt(),
                  stored.expiresAt(),
                  latest.rotateAt());
          return driveToActive(updated, now);
        }
        if (latest.directoryControlled() && !latest.providerOrder().contains(stored.provider())) {
          throw new IllegalArgumentException(
              "provider is not armed for " + stored.service() + ": " + stored.provider());
        }
        if (latest.isLive()) {
          if (latest.state() == LeaseState.ACTIVE) {
            appendTransition(latest.atState(LeaseState.DRAINING, now));
          } else {
            appendTransition(latest.atState(LeaseState.RETIRED, now));
          }
        }
      }
      boolean directoryControlled = latest != null && latest.directoryControlled();
      List<TunnelProvider> providerOrder =
          latest == null
              ? List.of(stored.provider())
              : providerOrderStartingWith(latest.providerOrder(), stored.provider());
      LeaseRecord created =
          new LeaseRecord(
              stored.service(),
              gadget,
              stored.generation(),
              LeaseState.STARTED,
              Optional.of(stored.provider()),
              Optional.of(stored.endpoint()),
              stored.health(),
              providerOrder,
              now,
              now,
              stored.leaseExpiresAt(),
              stored.expiresAt(),
              rotateAt(now, providerOrder, List.of(), now + leaseMillis),
              directoryControlled);
      recordInitial(created);
      return driveToActive(created, now);
    }
  }

  /** Applies a reported heartbeat health update to the matching live lease. */
  public Optional<LeaseRecord> heartbeat(
      String gadget, String service, long generation, EndpointHealth health, long now) {
    requireText(gadget, "gadget");
    requireText(service, "service");
    Objects.requireNonNull(health, "health");
    synchronized (lock) {
      Optional<LeaseRecord> found = lease(service, generation);
      if (found.isEmpty()) {
        return Optional.empty();
      }
      LeaseRecord record = found.get();
      if (!record.gadget().equals(gadget) || !record.isLive()) {
        return Optional.empty();
      }
      LeaseRecord updated = record.withHealth(health, now, now + leaseMillis);
      appendTransition(updated);
      return Optional.of(updated);
    }
  }

  /** Reconciles an agent reconnect claim without rotating an unchanged current endpoint. */
  public void reconciled(String gadget, Endpoint endpoint, long now) {
    requireText(gadget, "gadget");
    Objects.requireNonNull(endpoint, "endpoint");
    synchronized (lock) {
      Optional<LeaseRecord> latest = latest(endpoint.service());
      if (latest.isEmpty()) {
        registered(gadget, endpoint, now);
        return;
      }
      LeaseRecord record = latest.get();
      if (!record.gadget().equals(gadget)) {
        throw new IllegalStateException(
            "service " + endpoint.service() + " is owned by another gadget");
      }
      if (endpoint.generation() > record.generation()) {
        registered(gadget, endpoint, now);
        return;
      }
      if (endpoint.generation() < record.generation() || !record.isLive()) {
        throw new IllegalStateException(
            "stale reconnect endpoint for "
                + endpoint.service()
                + " generation "
                + endpoint.generation());
      }
      LeaseRecord updated =
          record.withEndpoint(
              endpoint.provider(),
              endpoint.endpoint(),
              endpoint.health(),
              now,
              endpoint.leaseExpiresAt(),
              endpoint.expiresAt(),
              record.rotateAt());
      addRecord(updated);
    }
  }

  /** Marks an old generation retired when the directory handover coordinator retires it. */
  public void handoverRetired(String service, long oldGeneration, long now) {
    requireText(service, "service");
    synchronized (lock) {
      lease(service, oldGeneration)
          .filter(LeaseRecord::isLive)
          .ifPresent(record -> appendTransition(record.atState(LeaseState.RETIRED, now)));
    }
  }

  /** Retires leases whose lease window or provider expiry passed at {@code now}. */
  public void tick(long now) {
    List<RotateWork> due = new ArrayList<>();
    synchronized (lock) {
      retireExpired(now);
      for (String service : leasesByService.keySet()) {
        Optional<LeaseRecord> latest = latest(service);
        if (latest.isEmpty()) {
          continue;
        }
        LeaseRecord record = latest.get();
        if (record.state() == LeaseState.ACTIVE
            && record.directoryControlled()
            && record.rotateAt() <= now
            && !pendingByService.containsKey(service)
            && !reservedRotations.contains(service)) {
          reservedRotations.add(service);
          due.add(new RotateWork(record, strategy(record.gadget(), service)));
        }
      }
    }
    for (RotateWork work : due) {
      rotate(work, now);
    }
  }

  /** Applies a provider ACK; rotation ACKs retire draining generations and stop ACKs retire all. */
  public boolean commandAcknowledged(String gadget, AgentCommand command, long now) {
    requireText(gadget, "gadget");
    Objects.requireNonNull(command, "command");
    synchronized (lock) {
      PendingCommand pending = pendingByService.get(command.service());
      if (pending != null) {
        if (!pending.command().commandId().equals(command.commandId())
            || !pending.gadget().equals(gadget)) {
          return false;
        }
        pendingByService.remove(command.service());
      } else if (!ownsAnyLiveLease(gadget, command.service())) {
        return false;
      }
      if (command.type() == CommandType.TEARDOWN || command.type() == CommandType.REVOKE) {
        retireService(command.service(), gadget, Optional.empty(), now);
      } else {
        retireService(command.service(), gadget, Optional.of(LeaseState.DRAINING), now);
      }
      return true;
    }
  }

  /** Fail-closed handling of a command whose ACK deadline passed or whose link was unavailable. */
  public void commandEscalated(AgentCommand command, long now) {
    Objects.requireNonNull(command, "command");
    synchronized (lock) {
      PendingCommand pending = pendingByService.get(command.service());
      String gadget = null;
      if (pending != null && pending.command().commandId().equals(command.commandId())) {
        pendingByService.remove(command.service());
        gadget = pending.gadget();
      }
      retireAllLive(command.service(), gadget, now);
    }
  }

  /** Retires every live lease owned by a revoked gadget; returns how many were retired. */
  public int revokeGadget(String gadget, long now) {
    requireText(gadget, "gadget");
    synchronized (lock) {
      int retired = 0;
      Set<String> services = new LinkedHashSet<>();
      for (LeaseRecord record : liveRecords()) {
        if (record.gadget().equals(gadget)) {
          appendTransition(record.atState(LeaseState.RETIRED, now));
          services.add(record.service());
          retired++;
        }
      }
      pendingByService.values().removeIf(pending -> pending.gadget().equals(gadget));
      reservedRotations.removeAll(services);
      return retired;
    }
  }

  /** Retires every live lease on directory shutdown. */
  public void shutdown(long now) {
    synchronized (lock) {
      for (LeaseRecord record : liveRecords()) {
        appendTransition(record.atState(LeaseState.RETIRED, now));
      }
      pendingByService.clear();
      reservedRotations.clear();
    }
  }

  /** Latest lease generation for a service, if any. */
  public Optional<LeaseRecord> lease(String service) {
    synchronized (lock) {
      return latest(service);
    }
  }

  /** One specific lease generation for a service. */
  public Optional<LeaseRecord> lease(String service, long generation) {
    synchronized (lock) {
      Map<Long, LeaseRecord> generations = leasesByService.get(service);
      return generations == null
          ? Optional.empty()
          : Optional.ofNullable(generations.get(generation));
    }
  }

  /** Ordered state snapshots recorded for one service, including transition history. */
  public List<LeaseRecord> transitions(String service) {
    synchronized (lock) {
      return transitionLog.stream().filter(record -> record.service().equals(service)).toList();
    }
  }

  /** Armed provider order for the admitted gadget/service pair, when one was armed. */
  public Optional<List<TunnelProvider>> providerOrder(String gadget, String service) {
    synchronized (lock) {
      return latest(service)
          .filter(record -> record.gadget().equals(gadget))
          .map(LeaseRecord::providerOrder)
          .filter(order -> !order.isEmpty());
    }
  }

  /** Derives the provider strategy from a manifest, matching the legacy admission defaults. */
  public static Optional<ProviderStrategy> strategyFor(AgentManifest manifest) {
    try {
      ProviderConstraints constraints =
          ProviderConstraints.fromObject(JsonObject.of(manifest.constraints()));
      return Optional.of(new ProviderStrategy(manifest.prefer(), constraints));
    } catch (IllegalArgumentException invalidConstraints) {
      try {
        ProviderConstraints defaults =
            new ProviderConstraints(TunnelProtocol.HTTP, Optional.empty(), false);
        return Optional.of(new ProviderStrategy(manifest.prefer(), defaults));
      } catch (IllegalArgumentException invalidPrefer) {
        return Optional.empty();
      }
    }
  }

  private void rotate(RotateWork work, long now) {
    String service = work.record().service();
    String gadget = work.record().gadget();
    List<TunnelProvider> order = rotationOrder(work, now);
    AgentCommand command = null;
    try {
      if (order.isEmpty() || !commands.isConnected(gadget)) {
        return;
      }
      command = commands.supervise(gadget, service, order, now + commandTimeoutMillis);
    } catch (RuntimeException error) {
      LOGGER.log(Level.WARNING, "lease rotation command failed for " + service, error);
    } finally {
      synchronized (lock) {
        if (command != null) {
          pendingByService.put(service, new PendingCommand(command, gadget));
        }
        reservedRotations.remove(service);
      }
    }
  }

  private List<TunnelProvider> rotationOrder(RotateWork work, long now) {
    Optional<ProviderStrategy> strategy = work.strategy();
    if (selector != null && strategy.isPresent()) {
      ProviderSelection selection = selector.select(work.record().service(), strategy.get(), now);
      List<ProviderTemplate> armed =
          catalog.arm(selection.viableProviders(), strategy.get().constraints().protocol());
      if (!armed.isEmpty()) {
        return armed.stream().map(ProviderTemplate::provider).toList();
      }
    }
    return work.record().providerOrder();
  }

  private LeaseRecord driveToActive(LeaseRecord record, long now) {
    LeaseRecord next = appendTransition(record.atState(LeaseState.REGISTERED, now));
    next = appendTransition(next.atState(LeaseState.PUBLISHED, now));
    next = appendTransition(next.atState(LeaseState.PROBING, now));
    return appendTransition(next.atState(LeaseState.ACTIVE, now));
  }

  private void recordInitial(LeaseRecord record) {
    appendTransition(record);
  }

  private LeaseRecord appendTransition(LeaseRecord record) {
    addRecord(record);
    transitionLog.add(record);
    if (transitionLog.size() > 1024) {
      transitionLog.remove(0);
    }
    return record;
  }

  private void addRecord(LeaseRecord record) {
    leasesByService
        .computeIfAbsent(record.service(), ignored -> new LinkedHashMap<>())
        .put(record.generation(), record);
  }

  private void retireExpired(long now) {
    for (LeaseRecord record : liveRecords()) {
      if (record.leaseExpiresAt() <= now || record.expiresAt() <= now) {
        appendTransition(record.atState(LeaseState.RETIRED, now));
      }
    }
  }

  private void retireService(String service, String gadget, Optional<LeaseState> state, long now) {
    for (LeaseRecord record : liveRecords()) {
      if (record.service().equals(service)
          && record.gadget().equals(gadget)
          && state.map(expected -> expected == record.state()).orElse(true)) {
        appendTransition(record.atState(LeaseState.RETIRED, now));
      }
    }
  }

  private void retireAllLive(String service, String gadget, long now) {
    for (LeaseRecord record : liveRecords()) {
      if (record.service().equals(service) && (gadget == null || record.gadget().equals(gadget))) {
        appendTransition(record.atState(LeaseState.RETIRED, now));
      }
    }
  }

  private List<LeaseRecord> liveRecords() {
    List<LeaseRecord> live = new ArrayList<>();
    for (Map<Long, LeaseRecord> generations : leasesByService.values()) {
      for (LeaseRecord record : generations.values()) {
        if (record.isLive()) {
          live.add(record);
        }
      }
    }
    return live;
  }

  private Optional<LeaseRecord> latest(String service) {
    Map<Long, LeaseRecord> generations = leasesByService.get(service);
    if (generations == null || generations.isEmpty()) {
      return Optional.empty();
    }
    LeaseRecord latest = null;
    for (LeaseRecord record : generations.values()) {
      if (latest == null || record.generation() > latest.generation()) {
        latest = record;
      }
    }
    return Optional.ofNullable(latest);
  }

  private Optional<ProviderStrategy> strategy(String gadget, String service) {
    return Optional.ofNullable(strategiesByLease.get(leaseKey(gadget, service)));
  }

  private long rotateAt(
      long now,
      List<TunnelProvider> providerOrder,
      List<ProviderTemplate> templates,
      long fallbackRotateAt) {
    if (providerOrder.isEmpty()) {
      return fallbackRotateAt;
    }
    TunnelProvider provider = providerOrder.get(0);
    Optional<Duration> lifetime =
        templates.stream()
            .filter(template -> template.provider() == provider)
            .map(ProviderTemplate::lifetime)
            .filter(Optional::isPresent)
            .map(Optional::get)
            .findFirst();
    if (lifetime.isEmpty()) {
      lifetime = ProviderLifetimeTable.lifetime(provider);
    }
    return lifetime
        .map(duration -> ProviderLifetimeTable.acquireAt(now, duration))
        .orElse(now + leaseMillis);
  }

  private Optional<TunnelProvider> firstProvider(
      List<TunnelProvider> armedProviders, AgentManifest manifest) {
    if (!armedProviders.isEmpty()) {
      return Optional.of(armedProviders.get(0));
    }
    return manifest.prefer().stream()
        .filter(provider -> provider != TunnelProvider.AUTO)
        .findFirst();
  }

  private boolean ownsAnyLiveLease(String gadget, String service) {
    return liveRecords().stream()
        .anyMatch(record -> record.gadget().equals(gadget) && record.service().equals(service));
  }

  private static List<TunnelProvider> providerOrderStartingWith(
      List<TunnelProvider> providerOrder, TunnelProvider provider) {
    List<TunnelProvider> ordered = new ArrayList<>();
    ordered.add(provider);
    for (TunnelProvider item : providerOrder) {
      if (item != provider) {
        ordered.add(item);
      }
    }
    return List.copyOf(ordered);
  }

  private static String leaseKey(String gadget, String service) {
    return gadget + "\u0000" + service;
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }

  private record RotateWork(LeaseRecord record, Optional<ProviderStrategy> strategy) {}

  private record PendingCommand(AgentCommand command, String gadget) {}
}
