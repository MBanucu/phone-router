package dev.mbanucu.phonerouter.core.events;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Per-service fan-out of committed endpoint events to subscribed event clients. */
public final class EventHub implements EndpointEventPublisher {
  /** Delivers one serialized event to a subscriber; the subscriber disconnects by throwing. */
  @FunctionalInterface
  public interface EventSink {
    void send(String json) throws IOException;
  }

  private final Map<String, Set<Subscription>> subscribersByService = new HashMap<>();

  public Subscription subscribe(Set<String> services, EventSink sink) {
    Set<String> requiredServices = requireServices(services);
    Objects.requireNonNull(sink, "sink");
    Subscription subscription = new Subscription(requiredServices, sink);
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
    for (Subscription subscription : subscribersFor(event.service())) {
      subscription.deliver(json);
    }
  }

  private List<Subscription> subscribersFor(String service) {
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
    private final Set<String> services;
    private final EventSink sink;
    private volatile boolean closed;

    private Subscription(Set<String> services, EventSink sink) {
      this.services = services;
      this.sink = sink;
    }

    public Set<String> services() {
      return services;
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
