package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Directory side of the on-demand lease protocol: sends lease requests over live agent sockets and
 * matches the publisher's response by gadget, request id, service and deadline. No lease is stored.
 */
public final class OnDemandLeaseBroker implements OnDemandLeaseSource {
  /** Writes one serialized control frame to the owning gadget's socket. */
  @FunctionalInterface
  public interface Sink {
    void send(String json) throws IOException;
  }

  private final Object lock = new Object();
  private final LongSupplier clock;
  private final Supplier<String> requestIds;
  private final Map<String, Link> linksByGadget = new HashMap<>();
  private final Map<String, Pending> pendingById = new HashMap<>();

  public OnDemandLeaseBroker(LongSupplier clock) {
    this(clock, () -> UUID.randomUUID().toString());
  }

  public OnDemandLeaseBroker(LongSupplier clock, Supplier<String> requestIds) {
    this.clock = Objects.requireNonNull(clock, "clock");
    this.requestIds = Objects.requireNonNull(requestIds, "requestIds");
  }

  /** Registers the live agent socket for one gadget, replacing and failing any old link. */
  public Connection connect(String gadget, Sink sink) {
    RegistryValidation.requireText(gadget, "gadget");
    Objects.requireNonNull(sink, "sink");
    Link link = new Link(gadget, sink);
    synchronized (lock) {
      Link previous = linksByGadget.put(gadget, link);
      if (previous != null) {
        failPendingForLink(previous);
      }
      lock.notifyAll();
    }
    return new Connection(link);
  }

  @Override
  public Optional<OnDemandLease> request(String gadget, String service, long timeoutMillis) {
    RegistryValidation.requireText(gadget, "gadget");
    LeaseWireValidation.requireService(service);
    if (timeoutMillis <= 0) {
      throw new IllegalArgumentException("timeoutMillis must be positive: " + timeoutMillis);
    }
    String requestId = requestIds.get();
    long deadline = deadlineAfter(timeoutMillis);
    OnDemandLeaseRequest request = new OnDemandLeaseRequest(requestId, service, deadline);
    Link link;
    Pending pending;
    synchronized (lock) {
      link = linksByGadget.get(gadget);
      if (link == null) {
        return Optional.empty();
      }
      pending = new Pending(requestId, gadget, service, link, deadline);
      pendingById.put(requestId, pending);
    }
    try {
      link.sink.send(request.toJson());
    } catch (IOException | RuntimeException error) {
      synchronized (lock) {
        if (linksByGadget.get(gadget) == link) {
          linksByGadget.remove(gadget);
        }
        failPendingForLink(link);
        pendingById.remove(requestId, pending);
        lock.notifyAll();
      }
      return Optional.empty();
    }
    return awaitResponse(pending, timeoutMillis);
  }

  /** Matches one publisher frame delivered on the gadget's authenticated agent socket. */
  public void deliver(String gadget, JsonObject object) {
    RegistryValidation.requireText(gadget, "gadget");
    Objects.requireNonNull(object, "object");
    String type = object.requireString("type");
    if (OnDemandLeaseResponse.MESSAGE_TYPE.equals(type)) {
      OnDemandLeaseResponse response = OnDemandLeaseResponse.fromObject(object);
      complete(gadget, response.requestId(), response.service(), response.toLease());
      return;
    }
    if (OnDemandLeaseError.MESSAGE_TYPE.equals(type)) {
      OnDemandLeaseError error = OnDemandLeaseError.fromObject(object);
      complete(gadget, error.requestId(), error.service(), null);
      return;
    }
    throw new IllegalArgumentException("unknown lease message type: " + type);
  }

  int pendingCount() {
    synchronized (lock) {
      return pendingById.size();
    }
  }

  private long deadlineAfter(long timeoutMillis) {
    try {
      return Math.addExact(clock.getAsLong(), timeoutMillis);
    } catch (ArithmeticException overflow) {
      throw new IllegalArgumentException("request deadline overflow", overflow);
    }
  }

  private Optional<OnDemandLease> awaitResponse(Pending pending, long timeoutMillis) {
    long startedNanos = System.nanoTime();
    synchronized (lock) {
      long remainingMillis = timeoutMillis;
      while (!pending.done && remainingMillis > 0) {
        try {
          lock.wait(remainingMillis);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          pendingById.remove(pending.requestId, pending);
          return Optional.empty();
        }
        long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L;
        remainingMillis = timeoutMillis - elapsedMillis;
      }
      pendingById.remove(pending.requestId, pending);
      return pending.done ? Optional.ofNullable(pending.lease) : Optional.empty();
    }
  }

  private void complete(String gadget, String requestId, String service, OnDemandLease lease) {
    synchronized (lock) {
      Pending pending = pendingById.get(requestId);
      if (pending == null) {
        return;
      }
      if (!pending.gadget.equals(gadget) || !pending.service.equals(service)) {
        return;
      }
      pendingById.remove(requestId);
      if (clock.getAsLong() >= pending.deadline) {
        pending.lease = null;
      } else {
        pending.lease = lease;
      }
      pending.done = true;
      lock.notifyAll();
    }
  }

  private void close(Link link) {
    synchronized (lock) {
      if (linksByGadget.get(link.gadget) == link) {
        linksByGadget.remove(link.gadget);
      }
      failPendingForLink(link);
      lock.notifyAll();
    }
  }

  private void failPendingForLink(Link link) {
    List<String> failed = new ArrayList<>();
    for (Pending pending : pendingById.values()) {
      if (pending.link == link) {
        pending.done = true;
        pending.lease = null;
        failed.add(pending.requestId);
      }
    }
    for (String requestId : failed) {
      pendingById.remove(requestId);
    }
  }

  private record Link(String gadget, Sink sink) {}

  private static final class Pending {
    private final String requestId;
    private final String gadget;
    private final String service;
    private final Link link;
    private final long deadline;
    private OnDemandLease lease;
    private boolean done;

    private Pending(String requestId, String gadget, String service, Link link, long deadline) {
      this.requestId = requestId;
      this.gadget = gadget;
      this.service = service;
      this.link = link;
      this.deadline = deadline;
    }
  }

  /** One live agent socket registration; closing fails every pending request on that socket. */
  public final class Connection implements AutoCloseable {
    private final Link link;

    private Connection(Link link) {
      this.link = link;
    }

    @Override
    public void close() {
      OnDemandLeaseBroker.this.close(link);
    }
  }
}
