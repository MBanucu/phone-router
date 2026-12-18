package dev.mbanucu.phonerouter.core.tunnel;

/** Lifecycle state of a supervised tunnel binary. */
public enum ProcessState {
  /** Spawn requested; the runner waits for the process to announce its endpoint. */
  STARTING,
  /** Process is alive and its endpoint is known. */
  RUNNING,
  /** The binary could not be launched because it is missing or not executable. */
  BINARY_MISSING,
  /** The process died and no restart attempts remain. */
  FAILED,
  /** The runner is not running: stop() was called or start() was never called. */
  STOPPED
}
