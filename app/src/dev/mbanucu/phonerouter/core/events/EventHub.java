package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.handover.HandoverSubscriber;
import dev.mbanucu.phonerouter.core.handover.SubscriberKind;
import dev.mbanucu.phonerouter.core.handover.SubscriberPresence;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Per-service fan-out of committed endpoint events to subscribed event clients. */
public final class EventHub implements EndpointEventPublisher {
  /** Delivers one serialized event to a subscriber; the subscriber disconnects by throwing. */
  @FunctionalInterface
  public interface EventSink {
    void send(String json) throws IOException;
  }

  public static final int MAX_PENDING_EVENTS = 64;
  private static final long PUBLISH_WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(100L);
  private static final AtomicLong SUBSCRIBER_IDS = new AtomicLong();
  private final Map<String, Set<Subscription>> subscribersByService = new HashMap<>();
  private final Set<Subscription> allSubscriptions = new LinkedHashSet<>();

  public Subscription subscribe(Set<String> services, EventSink sink) {
    return subscribe(services, SubscriberKind.ACK_CAPABLE, sink);
  }

  public Subscription subscribe(Set<String> services, SubscriberKind kind, EventSink sink) {
    return subscribe(services, kind, sink, null, () -> {});
  }

  /** Subscribes an active subscriber owned by one bearer token hash, closing on revocation. */
  public Subscription subscribe(
      Set<String> services,
      SubscriberKind kind,
      EventSink sink,
      String ownerTokenHash,
      Runnable onClose) {
    return createSubscription(services, kind, sink, ownerTokenHash, onClose, true);
  }

  /**
   * Subscribes a buffered subscriber whose live delivery waits for {@link Subscription#activate} so
   * the endpoint can send its acknowledgement, snapshot and replay first.
   */
  public Subscription subscribeDeferred(
      Set<String> services,
      SubscriberKind kind,
      EventSink sink,
      String ownerTokenHash,
      Runnable onClose) {
    return createSubscription(services, kind, sink, ownerTokenHash, onClose, false);
  }

  private Subscription createSubscription(
      Set<String> services,
      SubscriberKind kind,
      EventSink sink,
      String ownerTokenHash,
      Runnable onClose,
      boolean active) {
    Objects.requireNonNull(kind, "kind");
    Set<String> requiredServices = requireServices(services);
    Objects.requireNonNull(sink, "sink");
    Objects.requireNonNull(onClose, "onClose");
    String owner = ownerTokenHash == null || ownerTokenHash.isBlank() ? null : ownerTokenHash;
    String subscriberId = "subscriber-" + SUBSCRIBER_IDS.incrementAndGet();
    Subscription subscription =
        new Subscription(subscriberId, requiredServices, kind, sink, owner, onClose, active);
    synchronized (subscribersByService) {
      for (String service : requiredServices) {
        subscribersByService
            .computeIfAbsent(service, key -> new LinkedHashSet<>())
            .add(subscription);
      }
      allSubscriptions.add(subscription);
    }
    subscription.startWriter();
    return subscription;
  }

  @Override
  public void publish(EndpointEvent event) {
    Objects.requireNonNull(event, "event");
    Delivery delivery = new Delivery(event.seq(), event.toJson());
    List<DeliveryWait> waits = new ArrayList<>();
    for (Subscription subscription : subscribersForPublish(event.service())) {
      long target = subscription.offer(delivery);
      if (target > 0) {
        waits.add(new DeliveryWait(subscription, target));
      }
    }
    awaitDelivery(waits);
  }

  /** Closes every live subscription owned by the revoked gadget token hash. */
  public int revokeTokenHash(String tokenHash) {
    if (tokenHash == null || tokenHash.isBlank()) {
      return 0;
    }
    List<Subscription> revoked;
    synchronized (subscribersByService) {
      revoked =
          allSubscriptions.stream()
              .filter(subscription -> !subscription.closed && tokenHash.equals(subscription.owner))
              .toList();
    }
    int closed = 0;
    for (Subscription subscription : revoked) {
      if (!subscription.closed) {
        subscription.close();
        closed++;
      }
    }
    return closed;
  }

  /** Snapshot of connected subscribers watching one service, for a handover required set. */
  public List<HandoverSubscriber> subscribersFor(String service) {
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    synchronized (subscribersByService) {
      Set<Subscription> subscribers = subscribersByService.get(service);
      if (subscribers == null) {
        return List.of();
      }
      List<HandoverSubscriber> snapshot = new ArrayList<>();
      for (Subscription subscription : subscribers) {
        if (!subscription.closed) {
          snapshot.add(
              new HandoverSubscriber(
                  subscription.id, subscription.kind, SubscriberPresence.CONNECTED));
        }
      }
      return List.copyOf(snapshot);
    }
  }

  private List<Subscription> subscribersForPublish(String service) {
    synchronized (subscribersByService) {
      Set<Subscription> subscribers = subscribersByService.get(service);
      return subscribers == null ? List.of() : List.copyOf(subscribers);
    }
  }

  private void remove(Subscription subscription) {
    synchronized (subscribersByService) {
      allSubscriptions.remove(subscription);
      for (String service : subscription.services()) {
        Set<Subscription> subscribers = subscribersByService.get(service);
        if (subscribers == null) {
          continue;
        }
        subscribers.remove(subscription);
        if (subscribers.isEmpty()) {
          subscribersByService.remove(service);
        }
      }
    }
  }

  private static void awaitDelivery(List<DeliveryWait> waits) {
    if (waits.isEmpty()) {
      return;
    }
    long deadline = System.nanoTime() + PUBLISH_WAIT_NANOS;
    for (DeliveryWait wait : waits) {
      if (!wait.subscription.awaitCompleted(wait.target, deadline)) {
        return;
      }
    }
  }

  private static Set<String> requireServices(Set<String> services) {
    Objects.requireNonNull(services, "services");
    if (services.isEmpty()) {
      throw new IllegalArgumentException("services must not be empty");
    }
    for (String service : services) {
      if (service == null || service.isBlank()) {
        throw new IllegalArgumentException("service must not be blank");
      }
    }
    return Set.copyOf(services);
  }

  private record Delivery(long seq, String json) {}

  private record DeliveryWait(Subscription subscription, long target) {}

  /** One subscriber's live watch over its services; closing it stops delivery. */
  public final class Subscription implements AutoCloseable {
    private final String id;
    private final Set<String> services;
    private final SubscriberKind kind;
    private final EventSink sink;
    private final String owner;
    private final Runnable onClose;
    private final Object lock = new Object();
    private final Deque<Delivery> pending = new ArrayDeque<>();
    private final Set<Long> skippedSequences = new HashSet<>();
    private final Thread writer;
    private volatile boolean closed;
    private boolean active;
    private boolean inFlight;
    private long accepted;
    private long completed;

    private Subscription(
        String id,
        Set<String> services,
        SubscriberKind kind,
        EventSink sink,
        String owner,
        Runnable onClose,
        boolean active) {
      this.id = id;
      this.services = services;
      this.kind = kind;
      this.sink = sink;
      this.owner = owner;
      this.onClose = onClose;
      this.active = active;
      this.writer = new Thread(this::writeLoop, "event-" + id);
      this.writer.setDaemon(true);
    }

    private void startWriter() {
      writer.start();
    }

    public String id() {
      return id;
    }

    public Set<String> services() {
      return services;
    }

    public SubscriberKind kind() {
      return kind;
    }

    public boolean isClosed() {
      return closed;
    }

    /**
     * Releases buffered live events after the endpoint handshake and replay are written, dropping
     * live copies whose sequence number was already replayed.
     */
    public void activate(Set<Long> replayedSequences) {
      Objects.requireNonNull(replayedSequences, "replayedSequences");
      synchronized (lock) {
        if (active) {
          return;
        }
        skippedSequences.addAll(replayedSequences);
        active = true;
        lock.notifyAll();
      }
    }

    long offer(Delivery delivery) {
      synchronized (lock) {
        if (closed) {
          return 0;
        }
        if (pending.size() >= MAX_PENDING_EVENTS) {
          return 0;
        }
        boolean idle = active && !inFlight && pending.isEmpty();
        pending.addLast(delivery);
        accepted++;
        lock.notifyAll();
        return idle ? accepted : 0;
      }
    }

    boolean awaitCompleted(long target, long deadlineNanos) {
      synchronized (lock) {
        while (!closed && completed < target) {
          long remaining = deadlineNanos - System.nanoTime();
          if (remaining <= 0) {
            return false;
          }
          try {
            TimeUnit.NANOSECONDS.timedWait(lock, remaining);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
          }
        }
        return true;
      }
    }

    private void writeLoop() {
      while (true) {
        Delivery next;
        synchronized (lock) {
          while (!closed && (!active || pending.isEmpty())) {
            try {
              lock.wait();
            } catch (InterruptedException interrupted) {
              if (closed) {
                return;
              }
            }
          }
          if (closed) {
            return;
          }
          next = pending.pollFirst();
          if (next == null) {
            continue;
          }
          if (skippedSequences.contains(next.seq())) {
            completed++;
            lock.notifyAll();
            continue;
          }
          inFlight = true;
        }
        try {
          sink.send(next.json());
        } catch (IOException | RuntimeException failure) {
          close();
          return;
        }
        synchronized (lock) {
          inFlight = false;
          completed++;
          lock.notifyAll();
        }
      }
    }

    @Override
    public void close() {
      synchronized (lock) {
        if (closed) {
          return;
        }
        closed = true;
        pending.clear();
        lock.notifyAll();
      }
      remove(this);
      if (Thread.currentThread() != writer) {
        writer.interrupt();
      }
      try {
        onClose.run();
      } catch (RuntimeException ignored) {
        // Closing the underlying connection is best-effort; the socket may already be gone.
      }
    }
  }
}
