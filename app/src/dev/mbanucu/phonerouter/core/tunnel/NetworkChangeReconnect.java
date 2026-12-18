package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.shortcut.LocalInterface;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

/**
 * Tick-driven network-change detector: compares the interface set on every tick, debounces flapping
 * before a change becomes stable, and runs the reconnect action once per stable change with capped
 * exponential backoff+jitter retries until it succeeds.
 */
public final class NetworkChangeReconnect implements AutoCloseable {
  public static final long DEFAULT_DEBOUNCE_MILLIS = 2_000L;

  @FunctionalInterface
  public interface ReconnectAction {
    void reconnect(long now);
  }

  /** Injectable clock, jitter source, retry policy, debounce window and diagnostics. */
  public record Config(
      LongSupplier clock,
      DoubleSupplier jitter,
      ReconnectBackoff backoff,
      long debounceMillis,
      ReconnectLog log) {
    public Config {
      Objects.requireNonNull(clock, "clock");
      Objects.requireNonNull(jitter, "jitter");
      Objects.requireNonNull(backoff, "backoff");
      Objects.requireNonNull(log, "log");
      if (debounceMillis < 0) {
        throw new IllegalArgumentException(
            "debounceMillis must not be negative: " + debounceMillis);
      }
    }

    public static Config defaults() {
      return new Config(
          System::currentTimeMillis,
          () -> ThreadLocalRandom.current().nextDouble(),
          ReconnectBackoff.defaults(),
          DEFAULT_DEBOUNCE_MILLIS,
          ReconnectLog.NONE);
    }
  }

  private final NetworkInterfaces interfaces;
  private final ReconnectAction action;
  private final LongSupplier clock;
  private final DoubleSupplier jitter;
  private final ReconnectBackoff backoff;
  private final long debounceMillis;
  private final ReconnectLog log;

  private String stableSignature;
  private String candidateSignature;
  private long candidateSince;
  private boolean initialized;
  private boolean reconnectPending;
  private int attempts;
  private long nextAttemptAt;
  private boolean closed;

  public NetworkChangeReconnect(
      NetworkInterfaces interfaces, ReconnectAction action, Config config) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    if (action == null) {
      throw new IllegalArgumentException("action must not be null");
    }
    Objects.requireNonNull(config, "config");
    this.interfaces = interfaces;
    this.action = action;
    this.clock = config.clock();
    this.jitter = config.jitter();
    this.backoff = config.backoff();
    this.debounceMillis = config.debounceMillis();
    this.log = config.log();
  }

  /** Ticks using the configured clock. */
  public void tick() {
    tick(clock.getAsLong());
  }

  /** Detects changes, debounces flapping and runs/retries the reconnect action when due. */
  public void tick(long now) {
    if (now < 0) {
      throw new IllegalArgumentException("now must not be negative: " + now);
    }
    String observed;
    try {
      observed = signatureOf(interfaces.enumerate());
    } catch (IOException error) {
      log.warn("network change interface enumeration failed: " + messageOf(error));
      return;
    }
    boolean attemptDue = false;
    String changedFrom = null;
    synchronized (this) {
      if (closed) {
        return;
      }
      if (!initialized) {
        stableSignature = observed;
        initialized = true;
        return;
      }
      if (observed.equals(stableSignature)) {
        candidateSignature = null;
      } else if (observed.equals(candidateSignature)) {
        if (now - candidateSince >= debounceMillis) {
          changedFrom = stableSignature;
          stableSignature = observed;
          candidateSignature = null;
          reconnectPending = true;
          attempts = 0;
          nextAttemptAt = now;
        }
      } else {
        candidateSignature = observed;
        candidateSince = now;
      }
      attemptDue = reconnectPending && now >= nextAttemptAt;
    }
    if (changedFrom != null) {
      log.info(
          "network changed from <" + changedFrom + "> to <" + observed + ">, scheduling reconnect");
    }
    if (!attemptDue) {
      return;
    }
    RuntimeException failure = null;
    try {
      action.reconnect(now);
    } catch (RuntimeException error) {
      failure = error;
    }
    String outcome;
    synchronized (this) {
      if (closed) {
        return;
      }
      if (failure == null) {
        reconnectPending = false;
        attempts = 0;
        outcome = "network reconnect completed";
      } else {
        attempts++;
        long delay = backoff.delayMillis(attempts, jitter.getAsDouble());
        nextAttemptAt = now + delay;
        outcome =
            "network reconnect failed (attempt "
                + attempts
                + "), retrying in "
                + delay
                + "ms: "
                + messageOf(failure);
      }
    }
    if (failure == null) {
      log.info(outcome);
    } else {
      log.warn(outcome);
    }
  }

  /** Clears any pending retry and ignores later ticks; safe to call more than once. */
  @Override
  public synchronized void close() {
    closed = true;
    reconnectPending = false;
    candidateSignature = null;
  }

  private static String signatureOf(List<LocalInterface> localInterfaces) {
    if (localInterfaces == null) {
      throw new IllegalStateException("network interface enumeration returned null");
    }
    StringBuilder signature = new StringBuilder();
    for (LocalInterface localInterface : localInterfaces) {
      if (localInterface == null) {
        throw new IllegalStateException("network interface enumeration returned null entry");
      }
      signature
          .append(localInterface.kind().wireValue())
          .append(' ')
          .append(localInterface.name())
          .append(' ')
          .append(String.join(",", localInterface.addresses()))
          .append(';');
    }
    return signature.toString();
  }

  private static String messageOf(Throwable error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
  }
}
