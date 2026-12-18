package dev.mbanucu.phonerouter.core.alert;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Applies alert strategy limits, selects channels and delivers asynchronously on a bounded worker
 * pool so a slow or dead channel cannot block supervisor or handover paths.
 */
public final class AlertService implements AutoCloseable {
  private static final Logger LOGGER = Logger.getLogger(AlertService.class.getName());
  private static final int MAX_WORKERS = 2;
  private static final int QUEUE_CAPACITY = 32;

  private final AlertChannelSelector selector;
  private final AlertStrategy strategy;
  private final LongSupplier clock;
  private final AlertRateGate rateGate = new AlertRateGate();
  private final Executor dispatcher;
  private final boolean ownsDispatcher;

  public AlertService(AlertChannelRegistry registry, AlertStrategy strategy) {
    this(registry, strategy, System::currentTimeMillis);
  }

  public AlertService(AlertChannelRegistry registry, AlertStrategy strategy, LongSupplier clock) {
    this(registry, strategy, clock, boundedDispatcher(), true);
  }

  public AlertService(
      AlertChannelRegistry registry,
      AlertStrategy strategy,
      LongSupplier clock,
      Executor dispatcher) {
    this(registry, strategy, clock, dispatcher, false);
  }

  private AlertService(
      AlertChannelRegistry registry,
      AlertStrategy strategy,
      LongSupplier clock,
      Executor dispatcher,
      boolean ownsDispatcher) {
    this.selector = new AlertChannelSelector(Objects.requireNonNull(registry, "registry"));
    this.strategy = Objects.requireNonNull(strategy, "strategy");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    this.ownsDispatcher = ownsDispatcher;
  }

  /** Applies dedupe/rate limits and schedules delivery to the first working viable channel. */
  public AlertFireResult fire(AlertEvent event) {
    Objects.requireNonNull(event, "event");
    long now = clock.getAsLong();
    Optional<String> rejection = rateGate.rejection(event, now, strategy);
    if (rejection.isPresent()) {
      LOGGER.info("alert suppressed for service " + event.service() + ": " + rejection.get());
      return new AlertFireResult(false, rejection.get());
    }
    AlertSelection selection = selector.select(strategy, event);
    if (selection.chosen().isEmpty()) {
      LOGGER.warning(
          "no viable alert channel for service " + event.service() + ": " + selection.reason());
      return new AlertFireResult(false, selection.reason());
    }
    try {
      List<AlertChannel> channels = selection.viableChannels();
      dispatcher.execute(() -> deliver(event, channels));
    } catch (RejectedExecutionException queueFull) {
      LOGGER.warning("alert delivery queue full; dropping alert for service " + event.service());
      return new AlertFireResult(false, "alert queue full");
    }
    return new AlertFireResult(true, selection.reason());
  }

  private static void deliver(AlertEvent event, List<AlertChannel> channels) {
    for (AlertChannel channel : channels) {
      try {
        channel.deliver(event);
        return;
      } catch (IOException | RuntimeException failure) {
        LOGGER.log(
            Level.WARNING,
            "alert delivery failed via " + channel.kind().wireValue() + " for " + event.service(),
            failure);
      }
    }
    LOGGER.warning("alert delivery failed on every viable channel for " + event.service());
  }

  @Override
  public void close() {
    if (ownsDispatcher && dispatcher instanceof ExecutorService service) {
      service.shutdownNow();
    }
  }

  private static Executor boundedDispatcher() {
    AtomicInteger threadIds = new AtomicInteger();
    return new ThreadPoolExecutor(
        MAX_WORKERS,
        MAX_WORKERS,
        30L,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(QUEUE_CAPACITY),
        task -> {
          Thread thread = new Thread(task, "alert-delivery-" + threadIds.incrementAndGet());
          thread.setDaemon(true);
          return thread;
        });
  }
}
