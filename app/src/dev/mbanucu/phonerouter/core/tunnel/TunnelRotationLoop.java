package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.handover.HandoverCoordinator;
import dev.mbanucu.phonerouter.core.handover.HandoverReason;
import dev.mbanucu.phonerouter.core.handover.HandoverRequest;
import dev.mbanucu.phonerouter.core.handover.HandoverRetirement;
import dev.mbanucu.phonerouter.core.handover.HandoverStarted;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Rotates supervised tunnels when their acquire deadline arrives: starts a healthy replacement,
 * dual-serves it, flips the directory primary through the handover coordinator, and retires the old
 * tunnel when the handover barrier completes. Renews running tunnel leases and isolates one
 * service's rotation failure with exponential backoff from the others.
 */
public final class TunnelRotationLoop {
  private static final Logger LOGGER = Logger.getLogger(TunnelRotationLoop.class.getName());
  private static final Duration DRAIN_GRACE = Duration.ofSeconds(5);
  private static final Duration ACK_DEADLINE_LEAD = Duration.ofMinutes(1);
  private static final Duration INITIAL_RETRY_BACKOFF = Duration.ofSeconds(5);
  private static final Duration MAX_RETRY_BACKOFF = Duration.ofMinutes(5);
  private static final int MAX_BACKOFF_EXPONENT = 10;

  private final TunnelSupervisor supervisor;
  private final HandoverCoordinator handovers;
  private final LongSupplier clock;
  private final Function<String, HandoverMode> handoverModes;
  private final Map<String, RetryState> retries = new HashMap<>();
  private final List<BiConsumer<String, String>> failureListeners = new CopyOnWriteArrayList<>();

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

  /** Registers a callback invoked when a rotation attempt fails (service, safe code). */
  public void addFailureListener(BiConsumer<String, String> listener) {
    if (listener == null) {
      throw new IllegalArgumentException("listener must not be null");
    }
    failureListeners.add(listener);
  }

  /** Sweeps handover deadlines, renews running leases and rotates due services. */
  public void tick() {
    tick(clock.getAsLong());
  }

  /**
   * Sweeps handover deadlines, renews leases and rotates every service whose acquire deadline
   * passed.
   */
  public synchronized void tick(long now) {
    handovers.sweep(now);
    supervisor.renewLeases(now);
    rotateDue(now);
  }

  /**
   * Rotates every running service whose acquire deadline is at or before {@code now}; one service's
   * failure is recorded with exponential backoff and does not block the other services.
   */
  public synchronized List<String> rotateDue(long now) {
    List<ManagedService> services = supervisor.activeServices();
    Set<String> activeNames = new HashSet<>();
    for (ManagedService service : services) {
      activeNames.add(service.service());
    }
    retries.keySet().removeIf(name -> !activeNames.contains(name));

    List<String> rotated = new ArrayList<>();
    for (ManagedService service : services) {
      String name = service.service();
      RetryState retry = retries.get(name);
      if (retry != null && retry.nextAttemptAt() > now) {
        continue;
      }
      Optional<Long> dueAt = supervisor.rotationDueAt(name);
      if (dueAt.isEmpty() || dueAt.get() > now) {
        continue;
      }
      try {
        if (rotate(name, now)) {
          rotated.add(name);
          retries.remove(name);
        }
      } catch (RuntimeException error) {
        // rotate() recorded the failure and its backoff; continue with the other services.
      }
    }
    return List.copyOf(rotated);
  }

  /** Acquires and flips one replacement for a running service now; false when it is not running. */
  public synchronized boolean rotate(String service, long now) {
    return rotateWithReason(service, now, HandoverReason.ROTATION);
  }

  /**
   * Rotates every active managed tunnel immediately because a leak is suspected: each replacement
   * retires its old tunnel without waiting for subscriber ACKs, and one failure does not block the
   * other services.
   */
  public synchronized List<String> rotateAllOnLeak(long now) {
    List<String> rotated = new ArrayList<>();
    for (ManagedService service : supervisor.activeServices()) {
      String name = service.service();
      try {
        if (rotateWithReason(name, now, HandoverReason.LEAK)) {
          rotated.add(name);
          retries.remove(name);
        }
      } catch (RuntimeException error) {
        // rotateWithReason recorded the failure and backoff; continue with the other services.
      }
    }
    return List.copyOf(rotated);
  }

  private boolean rotateWithReason(String service, long now, HandoverReason reason) {
    Objects.requireNonNull(service, "service");
    Optional<TunnelSupervisor.RotationTarget> target = supervisor.findRotationTarget(service);
    if (target.isEmpty()) {
      retries.remove(service);
      return false;
    }
    TunnelSupervisor.RotationTarget current = target.get();
    long oldGeneration = current.endpoint().generation();
    TunnelAcquisition acquired = null;
    boolean tracked = false;
    try {
      acquired = supervisor.acquireReplacement(current, now);
      HandoverStarted started;
      synchronized (supervisor) {
        supervisor.trackRetiring(service, oldGeneration, current.plugin());
        tracked = true;
        HandoverRequest request =
            new HandoverRequest(
                service,
                acquired.proposal(),
                reason,
                handoverModes.apply(service),
                ackDeadline(now, current.endpoint().expiresAt()),
                DRAIN_GRACE.toMillis());
        started = handovers.start(request, now);
        supervisor.promote(service, acquired, started.endpoint(), current.plugin());
      }
      retries.remove(service);
      return true;
    } catch (RuntimeException error) {
      recordFailure(service, now, error);
      if (tracked) {
        supervisor.untrackRetiring(service, oldGeneration);
      }
      if (acquired != null) {
        supervisor.stopAcquisition(acquired, error);
      }
      throw error;
    }
  }

  /** Last rotation failure recorded for a service, if any; cleared after a successful rotation. */
  public synchronized Optional<RuntimeException> lastFailure(String service) {
    RetryState retry = retries.get(Objects.requireNonNull(service, "service"));
    return retry == null ? Optional.empty() : Optional.of(retry.lastFailure());
  }

  private void recordFailure(String service, long now, RuntimeException error) {
    int attempts = retries.containsKey(service) ? retries.get(service).attempts() + 1 : 1;
    long exponent = Math.min(attempts - 1, MAX_BACKOFF_EXPONENT);
    long delay =
        Math.min(INITIAL_RETRY_BACKOFF.toMillis() << exponent, MAX_RETRY_BACKOFF.toMillis());
    retries.put(service, new RetryState(attempts, now + delay, error));
    for (BiConsumer<String, String> listener : failureListeners) {
      try {
        listener.accept(service, "tunnel-rotation");
      } catch (RuntimeException listenerError) {
        LOGGER.log(Level.WARNING, "rotation failure listener failed for " + service, listenerError);
      }
    }
  }

  private void retireOldTunnel(HandoverRetirement retirement) {
    supervisor.retire(retirement.service(), retirement.oldGeneration());
  }

  private static long ackDeadline(long now, long oldExpiresAt) {
    long beforeExpiry = oldExpiresAt - ACK_DEADLINE_LEAD.toMillis();
    return Math.max(now + 1L, beforeExpiry);
  }

  private record RetryState(int attempts, long nextAttemptAt, RuntimeException lastFailure) {}
}
