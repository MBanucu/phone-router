package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.handover.HandoverCoordinator;
import dev.mbanucu.phonerouter.core.handover.HandoverReason;
import dev.mbanucu.phonerouter.core.handover.HandoverRequest;
import dev.mbanucu.phonerouter.core.handover.HandoverRetirement;
import dev.mbanucu.phonerouter.core.handover.HandoverStarted;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Rotates supervised tunnels when their acquire deadline arrives: starts a healthy replacement,
 * dual-serves it, flips the directory primary through the handover coordinator, and retires the old
 * tunnel when the handover barrier completes.
 */
public final class TunnelRotationLoop {
  private static final Duration DRAIN_GRACE = Duration.ofSeconds(5);
  private static final Duration ACK_DEADLINE_LEAD = Duration.ofMinutes(1);

  private final TunnelSupervisor supervisor;
  private final HandoverCoordinator handovers;
  private final LongSupplier clock;
  private final Function<String, HandoverMode> handoverModes;

  public TunnelRotationLoop(
      TunnelSupervisor supervisor, HandoverCoordinator handovers, LongSupplier clock) {
    this(supervisor, handovers, clock, service -> HandoverMode.ACK_BARRIER);
  }

  public TunnelRotationLoop(
      TunnelSupervisor supervisor,
      HandoverCoordinator handovers,
      LongSupplier clock,
      Function<String, HandoverMode> handoverModes) {
    this.supervisor = Objects.requireNonNull(supervisor, "supervisor");
    this.handovers = Objects.requireNonNull(handovers, "handovers");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.handoverModes = Objects.requireNonNull(handoverModes, "handoverModes");
    handovers.addRetirementListener(this::retireOldTunnel);
  }

  /** Sweeps handover deadlines and rotates due services using the injected clock. */
  public void tick() {
    tick(clock.getAsLong());
  }

  /** Sweeps handover deadlines and rotates every service whose acquire deadline has arrived. */
  public synchronized void tick(long now) {
    handovers.sweep(now);
    rotateDue(now);
  }

  /** Rotates every running service whose acquire deadline is at or before {@code now}. */
  public synchronized List<String> rotateDue(long now) {
    List<String> rotated = new ArrayList<>();
    for (ManagedService service : supervisor.activeServices()) {
      Optional<Long> dueAt = supervisor.rotationDueAt(service.service());
      if (dueAt.isPresent() && dueAt.get() <= now && rotate(service.service(), now)) {
        rotated.add(service.service());
      }
    }
    return List.copyOf(rotated);
  }

  /** Acquires and flips one replacement for a running service now; false when it is not running. */
  public synchronized boolean rotate(String service, long now) {
    Objects.requireNonNull(service, "service");
    Optional<Endpoint> current = supervisor.activeEndpoint(service);
    if (current.isEmpty()) {
      return false;
    }
    Endpoint oldEndpoint = current.get();
    ManagedService config = supervisor.requireActiveService(service);
    TunnelAcquisition acquired = supervisor.acquireReplacement(config, now);
    long oldGeneration = oldEndpoint.generation();
    supervisor.trackRetiring(service, oldGeneration);
    HandoverRequest request =
        new HandoverRequest(
            service,
            acquired.proposal(),
            HandoverReason.ROTATION,
            handoverModes.apply(service),
            ackDeadline(now, oldEndpoint.expiresAt()),
            DRAIN_GRACE.toMillis());
    HandoverStarted started;
    try {
      started = handovers.start(request, now);
    } catch (RuntimeException error) {
      supervisor.untrackRetiring(service, oldGeneration);
      supervisor.stopAcquisition(acquired);
      throw error;
    }
    supervisor.promote(service, acquired, started.endpoint());
    return true;
  }

  private void retireOldTunnel(HandoverRetirement retirement) {
    supervisor.retire(retirement.service(), retirement.oldGeneration());
  }

  private static long ackDeadline(long now, long oldExpiresAt) {
    long beforeExpiry = oldExpiresAt - ACK_DEADLINE_LEAD.toMillis();
    return Math.max(now + 1L, beforeExpiry);
  }
}
