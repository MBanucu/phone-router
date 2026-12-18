package dev.mbanucu.phonerouter.core.tunnel;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Supervises one external tunnel binary: spawns it, captures its merged output, parses its public
 * endpoint, kills it on stop, restarts it after unexpected death, and reports a missing binary as a
 * state instead of an exception.
 */
public final class ProcessRunner {
  private static final int MAX_CAPTURED_LINES = 200;
  private static final long STOP_JOIN_MILLIS = 2000;

  private final ProcessRunnerConfig config;
  private final EndpointParser parser;
  private final Deque<String> capturedOutput = new ArrayDeque<>();
  private final Object lock = new Object();

  private Thread supervisor;
  private Process process;
  private ProcessState state = ProcessState.STOPPED;
  private Optional<String> endpoint = Optional.empty();
  private int restarts;
  private boolean stopRequested;

  public ProcessRunner(ProcessRunnerConfig config, EndpointParser parser) {
    if (config == null) {
      throw new IllegalArgumentException("config must not be null");
    }
    if (parser == null) {
      throw new IllegalArgumentException("parser must not be null");
    }
    this.config = config;
    this.parser = parser;
  }

  /** Starts the process and its supervisor thread; returns before the endpoint is known. */
  public void start() {
    synchronized (lock) {
      if (supervisor != null && supervisor.isAlive()) {
        throw new IllegalStateException("process runner already started");
      }
      stopRequested = false;
      restarts = 0;
      endpoint = Optional.empty();
      capturedOutput.clear();
      state = ProcessState.STARTING;
      supervisor = new Thread(this::supervise, "tunnel-process-runner");
      supervisor.setDaemon(true);
      supervisor.start();
    }
  }

  /** Waits until the runner leaves STARTING or the timeout passes; true when RUNNING. */
  public boolean awaitReady(Duration timeout) {
    if (timeout == null || timeout.isNegative()) {
      throw new IllegalArgumentException("timeout must not be null or negative: " + timeout);
    }
    long deadline = System.nanoTime() + timeout.toNanos();
    synchronized (lock) {
      while (state == ProcessState.STARTING) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
          return false;
        }
        try {
          TimeUnit.NANOSECONDS.timedWait(lock, remaining);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          return false;
        }
      }
      return state == ProcessState.RUNNING;
    }
  }

  /** Kills the process and ends the supervisor; safe to call at any time. */
  public void stop() {
    Process toKill;
    Thread worker;
    synchronized (lock) {
      stopRequested = true;
      state = ProcessState.STOPPED;
      endpoint = Optional.empty();
      toKill = process;
      worker = supervisor;
      lock.notifyAll();
    }
    if (toKill != null) {
      toKill.destroyForcibly();
    }
    if (worker != null) {
      worker.interrupt();
      join(worker);
    }
  }

  public ProcessState state() {
    synchronized (lock) {
      return state;
    }
  }

  public Optional<String> endpoint() {
    synchronized (lock) {
      return endpoint;
    }
  }

  /** Captured stdout and stderr lines, oldest dropped past the cap. */
  public List<String> output() {
    synchronized (lock) {
      return List.copyOf(capturedOutput);
    }
  }

  public int restarts() {
    synchronized (lock) {
      return restarts;
    }
  }

  private void supervise() {
    while (!isStopRequested()) {
      Process running = spawn();
      if (running == null) {
        return;
      }
      readOutput(running);
      awaitExit(running);
      clearProcess(running);
      if (isStopRequested() || !scheduleRestart()) {
        return;
      }
    }
  }

  private Process spawn() {
    Process started;
    try {
      started = new ProcessBuilder(config.command()).redirectErrorStream(true).start();
    } catch (IOException e) {
      synchronized (lock) {
        if (!stopRequested) {
          state = ProcessState.BINARY_MISSING;
          lock.notifyAll();
        }
      }
      return null;
    }
    synchronized (lock) {
      if (stopRequested) {
        started.destroyForcibly();
        return null;
      }
      process = started;
      state = ProcessState.STARTING;
      endpoint = Optional.empty();
      lock.notifyAll();
    }
    return started;
  }

  private void readOutput(Process running) {
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(running.getInputStream(), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        recordLine(line);
      }
    } catch (IOException e) {
      // The stream closes when the process exits or stop() kills it; awaitExit sees the death.
    }
  }

  private void recordLine(String line) {
    synchronized (lock) {
      if (stopRequested) {
        return;
      }
      if (capturedOutput.size() == MAX_CAPTURED_LINES) {
        capturedOutput.removeFirst();
      }
      capturedOutput.addLast(line);
      if (endpoint.isPresent()) {
        return;
      }
      Optional<String> parsed = parser.endpointIn(line);
      if (parsed.isEmpty()) {
        return;
      }
      endpoint = parsed;
      state = ProcessState.RUNNING;
      lock.notifyAll();
    }
  }

  private static void awaitExit(Process running) {
    try {
      running.waitFor();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void clearProcess(Process running) {
    synchronized (lock) {
      if (process == running) {
        process = null;
      }
    }
  }

  private boolean scheduleRestart() {
    synchronized (lock) {
      if (stopRequested) {
        return false;
      }
      if (restarts >= config.maxRestarts()) {
        state = ProcessState.FAILED;
        lock.notifyAll();
        return false;
      }
      restarts++;
      state = ProcessState.STARTING;
      endpoint = Optional.empty();
      lock.notifyAll();
    }
    return sleepRestartDelay();
  }

  private boolean sleepRestartDelay() {
    Duration delay = config.restartDelay();
    if (delay.isZero()) {
      return !isStopRequested();
    }
    try {
      Thread.sleep(delay.toMillis());
      return !isStopRequested();
    } catch (InterruptedException e) {
      return false;
    }
  }

  private boolean isStopRequested() {
    synchronized (lock) {
      return stopRequested;
    }
  }

  private static void join(Thread worker) {
    try {
      worker.join(STOP_JOIN_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
