package dev.mbanucu.phonerouter.core.graph;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Live directory graph feed: rebuilds the snapshot on directory events and notifies observers only
 * when the blocks or arrows change; timestamp-only rebuilds stay silent.
 */
public final class DirectoryGraphFeed {
  private static final Logger LOGGER = Logger.getLogger(DirectoryGraphFeed.class.getName());

  /** Receives one graph snapshot, or empty when the directory stopped or the build failed. */
  public interface Observer {
    void changed(Optional<NetworkGraph> graph);
  }

  /** Registration handle; closing removes the observer idempotently. */
  public interface Subscription extends AutoCloseable {
    @Override
    void close();
  }

  private final Supplier<NetworkGraph> source;
  private final Object lock = new Object();
  private final List<Observer> observers = new CopyOnWriteArrayList<>();
  private Optional<NetworkGraph> current = Optional.empty();
  private boolean published;
  private long revision;

  public DirectoryGraphFeed(Supplier<NetworkGraph> source) {
    if (source == null) {
      throw new IllegalArgumentException("source must not be null");
    }
    this.source = source;
  }

  public Subscription observe(Observer observer) {
    if (observer == null) {
      throw new IllegalArgumentException("observer must not be null");
    }
    observers.add(observer);
    AtomicBoolean closed = new AtomicBoolean();
    return () -> {
      if (closed.compareAndSet(false, true)) {
        observers.remove(observer);
      }
    };
  }

  /** Rebuilds the graph fail-closed to empty and notifies observers only on content changes. */
  public Optional<NetworkGraph> refresh() {
    Optional<NetworkGraph> next;
    try {
      next = Optional.of(validGraph(source.get()));
    } catch (RuntimeException error) {
      LOGGER.log(Level.WARNING, "directory graph refresh failed", error);
      next = Optional.empty();
    }
    return publishIfChanged(next);
  }

  /** Delivers the stopped state once after the directory shuts down. */
  public Optional<NetworkGraph> stopped() {
    return publishIfChanged(Optional.empty());
  }

  /** Last delivered snapshot, or empty while stopped or after a failed build. */
  public Optional<NetworkGraph> current() {
    synchronized (lock) {
      return current;
    }
  }

  /** Counts delivered content changes since creation. */
  public long revision() {
    synchronized (lock) {
      return revision;
    }
  }

  private Optional<NetworkGraph> publishIfChanged(Optional<NetworkGraph> next) {
    Optional<NetworkGraph> delivered;
    synchronized (lock) {
      if (published && sameContent(current, next)) {
        return current;
      }
      current = next;
      published = true;
      revision++;
      delivered = current;
    }
    notifyObservers(delivered);
    return delivered;
  }

  private static boolean sameContent(Optional<NetworkGraph> first, Optional<NetworkGraph> second) {
    if (first.isEmpty() || second.isEmpty()) {
      return first.isEmpty() && second.isEmpty();
    }
    return first.get().hasSameContent(second.get());
  }

  private void notifyObservers(Optional<NetworkGraph> graph) {
    for (Observer observer : observers) {
      try {
        observer.changed(graph);
      } catch (RuntimeException error) {
        LOGGER.log(Level.WARNING, "directory graph observer failed", error);
      }
    }
  }

  private static NetworkGraph validGraph(NetworkGraph graph) {
    if (graph == null) {
      throw new IllegalArgumentException("graph must not be null");
    }
    return graph;
  }
}
