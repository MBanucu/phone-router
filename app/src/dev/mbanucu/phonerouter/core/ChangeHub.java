package dev.mbanucu.phonerouter.core;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Android-free observable state change broadcaster shared by services, controls and UI. */
public final class ChangeHub {
  private static final Logger LOGGER = Logger.getLogger(ChangeHub.class.getName());

  /** Receives a monotonically increasing notification generation after a state change. */
  public interface Observer {
    void changed(int generation);
  }

  /** Registration handle; closing removes the observer idempotently. */
  public interface Subscription extends AutoCloseable {
    @Override
    void close();
  }

  private final List<Observer> observers = new CopyOnWriteArrayList<>();
  private final AtomicInteger generation = new AtomicInteger();

  public Subscription observe(Observer observer) {
    Observer required = Objects.requireNonNull(observer, "observer");
    observers.add(required);
    return () -> observers.remove(required);
  }

  /** Broadcasts a change to every observer; a failing observer never blocks the others. */
  public void notifyChanged() {
    int next = generation.incrementAndGet();
    for (Observer observer : observers) {
      try {
        observer.changed(next);
      } catch (RuntimeException error) {
        LOGGER.log(Level.WARNING, "state change observer failed", error);
      }
    }
  }
}
