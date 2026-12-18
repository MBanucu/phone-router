package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.events.EndpointEvent;
import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.events.HandoverNotice;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Wires the pure handover state machine to the registry and events: start flips the endpoint and
 * announces the handover, subscriber ACKs drive the barrier, and retirement clears the fallback and
 * publishes endpoint.retired. Time is supplied by callers; a caller sweeps deadlines.
 */
public final class HandoverCoordinator {
  private static final Logger LOGGER = Logger.getLogger(HandoverCoordinator.class.getName());

  private final SqliteEndpointDao endpoints;
  private final SqliteEventLog eventLog;
  private final EventHub hub;
  private final EndpointEventPublisher publisher;
  private final HandoverCommandHook commandHook;
  private final Supplier<String> handoverIds;
  private final Map<String, ActiveHandover> active = new LinkedHashMap<>();
  private final List<Consumer<HandoverRetirement>> retirementListeners = new ArrayList<>();
  private final List<Consumer<HandoverStart>> startListeners = new CopyOnWriteArrayList<>();

  public HandoverCoordinator(SqliteEndpointDao endpoints, SqliteEventLog eventLog, EventHub hub) {
    this(
        endpoints,
        eventLog,
        hub,
        hub,
        (endpoint, reason, now) -> {},
        () -> "handover-" + UUID.randomUUID());
  }

  public HandoverCoordinator(
      SqliteEndpointDao endpoints,
      SqliteEventLog eventLog,
      EventHub hub,
      Supplier<String> handoverIds) {
    this(endpoints, eventLog, hub, hub, (endpoint, reason, now) -> {}, handoverIds);
  }

  public HandoverCoordinator(
      SqliteEndpointDao endpoints,
      SqliteEventLog eventLog,
      EventHub hub,
      EndpointEventPublisher publisher,
      HandoverCommandHook commandHook) {
    this(endpoints, eventLog, hub, publisher, commandHook, () -> "handover-" + UUID.randomUUID());
  }

  public HandoverCoordinator(
      SqliteEndpointDao endpoints,
      SqliteEventLog eventLog,
      EventHub hub,
      EndpointEventPublisher publisher,
      HandoverCommandHook commandHook,
      Supplier<String> handoverIds) {
    this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
    this.eventLog = Objects.requireNonNull(eventLog, "eventLog");
    this.hub = Objects.requireNonNull(hub, "hub");
    this.publisher = Objects.requireNonNull(publisher, "publisher");
    this.commandHook = Objects.requireNonNull(commandHook, "commandHook");
    this.handoverIds = Objects.requireNonNull(handoverIds, "handoverIds");
  }

  /** Registers a callback invoked whenever an old endpoint is retired. */
  public synchronized void addRetirementListener(Consumer<HandoverRetirement> listener) {
    if (listener == null) {
      throw new IllegalArgumentException("listener must not be null");
    }
    retirementListeners.add(listener);
  }

  /** Registers a callback invoked whenever a handover starts, with its reason and service. */
  public void addStartListener(Consumer<HandoverStart> listener) {
    if (listener == null) {
      throw new IllegalArgumentException("listener must not be null");
    }
    startListeners.add(listener);
  }

  /** Flips the registry to the replacement and announces the handover to subscribers. */
  public synchronized HandoverStarted start(HandoverRequest request, long now) {
    Objects.requireNonNull(request, "request");
    Endpoint current =
        endpoints
            .findByService(request.service())
            .orElseThrow(() ->
                new IllegalStateException("no current endpoint for service " + request.service()));
    HandoverStart start =
        new HandoverStart(
            handoverIds.get(),
            request.service(),
            current.generation(),
            current.generation() + 1,
            request.reason(),
            request.mode(),
            now,
            request.ackDeadline(),
            request.drainGraceMillis(),
            hub.subscribersFor(request.service()));
    HandoverStateMachine machine = new HandoverStateMachine(start);
    HandoverNotice notice =
        new HandoverNotice(
            start.handoverId(),
            start.reason().wireValue(),
            machine.requiresAcknowledgements(),
            start.ackDeadline());
    Endpoint stored =
        endpoints.flip(
            withFallback(request.replacement(), current.endpoint(), start.newGeneration()), notice);
    ActiveHandover handover = new ActiveHandover(start, machine, current);
    active.put(start.handoverId(), handover);
    commandHook.onHandover(current, start.reason(), now);
    notifyStartListeners(start);
    retireIfReady(handover, now);
    return new HandoverStarted(start.handoverId(), stored, machine.state(now));
  }

  private void notifyStartListeners(HandoverStart start) {
    for (Consumer<HandoverStart> listener : startListeners) {
      try {
        listener.accept(start);
      } catch (RuntimeException error) {
        LOGGER.log(Level.WARNING, "handover start listener failed for " + start.service(), error);
      }
    }
  }

  /** Applies one subscriber ACK; empty when the handover id or service is not active. */
  public synchronized Optional<AckOutcome> acknowledge(
      String subscriberId, EndpointAck ack, long now) {
    Objects.requireNonNull(ack, "ack");
    ActiveHandover handover = active.get(ack.handoverId());
    if (handover == null || !handover.start().service().equals(ack.service())) {
      return Optional.empty();
    }
    AckOutcome outcome =
        handover.machine().acknowledge(subscriberId, ack.activeSessionsOnOld(), now);
    retireIfReady(handover, now);
    return Optional.of(outcome);
  }

  /** Retires every handover whose drain grace or deadline has arrived, in start order. */
  public synchronized List<HandoverRetirement> sweep(long now) {
    List<HandoverRetirement> retirements = new ArrayList<>();
    for (ActiveHandover handover : List.copyOf(active.values())) {
      Optional<HandoverRetirement> retirement = handover.machine().retirement(now);
      if (retirement.isPresent()) {
        retire(handover, retirement.get());
        retirements.add(retirement.get());
      }
    }
    return List.copyOf(retirements);
  }

  private void retireIfReady(ActiveHandover handover, long now) {
    handover.machine().retirement(now).ifPresent(retirement -> retire(handover, retirement));
  }

  private void retire(ActiveHandover handover, HandoverRetirement retirement) {
    active.remove(handover.start().handoverId());
    endpoints.clearFallback(handover.start().service(), handover.start().newGeneration());
    HandoverNotice notice =
        new HandoverNotice(
            handover.start().handoverId(),
            handover.start().reason().wireValue(),
            false,
            handover.start().ackDeadline(),
            retirement.missingSubscribers());
    EndpointEvent event =
        eventLog.recordEndpointRetired(handover.oldEndpoint(), System.currentTimeMillis());
    publisher.publish(event.withHandover(notice));
    for (Consumer<HandoverRetirement> listener : List.copyOf(retirementListeners)) {
      listener.accept(retirement);
    }
  }

  private static Endpoint withFallback(Endpoint replacement, String fallback, long generation) {
    return new Endpoint(
        replacement.service(),
        replacement.gadget(),
        replacement.provider(),
        replacement.tunnelOwner(),
        replacement.endpoint(),
        generation,
        replacement.issuedAt(),
        replacement.expiresAt(),
        replacement.health(),
        replacement.leaseExpiresAt(),
        Optional.of(fallback),
        replacement.candidates());
  }

  private record ActiveHandover(
      HandoverStart start, HandoverStateMachine machine, Endpoint oldEndpoint) {}
}
