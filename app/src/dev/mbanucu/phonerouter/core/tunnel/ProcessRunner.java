package dev.mbanucu.phonerouter.core.tunnel;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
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
  private static final long OUTPUT_DRAIN_MILLIS = 200;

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

  /** Kills the process and its descendants and ends the supervisor; safe to call at any time. */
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
      destroyTree(toKill);
    }
    if (worker != null) {
      worker.interrupt();
      join(worker, STOP_JOIN_MILLIS);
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
      Thread reader = startOutputReader(running);
      awaitExit(running);
      afterExit(running, reader);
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
        destroyTree(started);
        return null;
      }
      process = started;
      state = ProcessState.STARTING;
      endpoint = Optional.empty();
      lock.notifyAll();
    }
    return started;
  }

  private Thread startOutputReader(Process running) {
    Thread reader = new Thread(() -> readOutput(running), "tunnel-process-output");
    reader.setDaemon(true);
    reader.start();
    return reader;
  }

  private void readOutput(Process running) {
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(running.getInputStream(), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        recordLine(running, line);
      }
    } catch (IOException e) {
      // The stream closes when the process exits or stop() kills it; the direct process exit
      // drives death detection so a descendant holding the pipe cannot hide it.
    }
  }

  private void recordLine(Process source, String line) {
    synchronized (lock) {
      if (stopRequested) {
        return;
      }
      if (capturedOutput.size() == MAX_CAPTURED_LINES) {
        capturedOutput.removeFirst();
      }
      capturedOutput.addLast(line);
      if (process != source || endpoint.isPresent()) {
        return;
      }
      Optional<String> parsed;
      try {
        parsed = parser.endpointIn(line);
      } catch (RuntimeException badLine) {
        // One hostile or malformed output line must not kill tunnel supervision.
        return;
      }
      if (parsed.isEmpty()) {
        return;
      }
      endpoint = parsed;
      state = ProcessState.RUNNING;
      lock.notifyAll();
    }
  }

  private void awaitExit(Process running) {
    while (true) {
      try {
        running.waitFor();
        return;
      } catch (InterruptedException e) {
        if (isStopRequested()) {
          destroyTree(running);
        }
      }
    }
  }

  private void afterExit(Process running, Thread reader) {
    join(reader, OUTPUT_DRAIN_MILLIS);
    boolean readerWedged = reader.isAlive();
    synchronized (lock) {
      if (process == running) {
        process = null;
      }
    }
    if (readerWedged) {
      closeQuietly(running);
      reader.interrupt();
    }
    destroyDescendants(running);
  }

  private boolean scheduleRestart() {
    synchronized (lock) {
      if (stopRequested) {
        return false;
      }
      if (restarts >= config.maxRestarts()) {
        state = ProcessState.FAILED;
        endpoint = Optional.empty();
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

  private static void destroyTree(Process target) {
    destroyDescendants(target);
    target.toHandle().destroyForcibly();
    target.destroyForcibly();
  }

  private static void destroyDescendants(Process target) {
    List<ProcessHandle> descendants = new ArrayList<>();
    target.toHandle().descendants().forEach(descendants::add);
    for (int index = descendants.size() - 1; index >= 0; index--) {
      descendants.get(index).destroyForcibly();
    }
  }

  private static void closeQuietly(Process running) {
    try {
      running.getInputStream().close();
    } catch (IOException ignored) {
      // The pipe is already closed when the process and its descendants exited.
    }
  }

  private static void join(Thread worker, long millis) {
    try {
      worker.join(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
