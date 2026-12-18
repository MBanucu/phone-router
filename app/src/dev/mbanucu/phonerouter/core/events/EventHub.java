package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.handover.HandoverSubscriber;
import dev.mbanucu.phonerouter.core.handover.SubscriberKind;
import dev.mbanucu.phonerouter.core.handover.SubscriberPresence;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Per-service fan-out of committed endpoint events to subscribed event clients. */
public final class EventHub implements EndpointEventPublisher {
  /** Delivers one serialized event to a subscriber; the subscriber disconnects by throwing. */
  @FunctionalInterface
  public interface EventSink {
    void send(String json) throws IOException;
  }

  private static final AtomicLong SUBSCRIBER_IDS = new AtomicLong();
  private final Map<String, Set<Subscription>> subscribersByService = new HashMap<>();

  public Subscription subscribe(Set<String> services, EventSink sink) {
    return subscribe(services, SubscriberKind.ACK_CAPABLE, sink);
  }

  public Subscription subscribe(Set<String> services, SubscriberKind kind, EventSink sink) {
    Objects.requireNonNull(kind, "kind");
    return subscribe(services, "subscriber-" + SUBSCRIBER_IDS.incrementAndGet(), kind, sink);
  }

  private Subscription subscribe(
      Set<String> services, String subscriberId, SubscriberKind kind, EventSink sink) {
    Set<String> requiredServices = requireServices(services);
    Objects.requireNonNull(sink, "sink");
    Subscription subscription = new Subscription(subscriberId, requiredServices, kind, sink);
    synchronized (subscribersByService) {
      for (String service : requiredServices) {
        subscribersByService
            .computeIfAbsent(service, key -> new LinkedHashSet<>())
            .add(subscription);
      }
    }
    return subscription;
  }

  @Override
  public void publish(EndpointEvent event) {
    Objects.requireNonNull(event, "event");
    String json = event.toJson();
    for (Subscription subscription : subscribersForPublish(event.service())) {
      subscription.deliver(json);
    }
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

  /** One subscriber's live watch over its services; closing it stops delivery. */
  public final class Subscription implements AutoCloseable {
    private final String id;
    private final Set<String> services;
    private final SubscriberKind kind;
    private final EventSink sink;
    private volatile boolean closed;

    private Subscription(String id, Set<String> services, SubscriberKind kind, EventSink sink) {
      this.id = id;
      this.services = services;
      this.kind = kind;
      this.sink = sink;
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

    void deliver(String json) {
      if (closed) {
        return;
      }
      try {
        sink.send(json);
      } catch (IOException e) {
        // The client's socket is gone; drop it so other subscribers keep receiving events.
        close();
      }
    }

    @Override
    public void close() {
      if (closed) {
        return;
      }
      closed = true;
      remove(this);
    }
  }
}
