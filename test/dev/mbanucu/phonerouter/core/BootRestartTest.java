package dev.mbanucu.phonerouter.core;

/** JVM tests for the Android-free restart-on-boot running flag. */
public final class BootRestartTest {
  public static void main(String[] args) {
    freshInstallDoesNotRestartOnBoot();
    startedServicePersistsRunningFlagAcrossReload();
    stoppedServiceClearsPersistedFlag();
    rejectsNullStore();
    System.out.println("PASS BootRestartTest");
  }

  private static void freshInstallDoesNotRestartOnBoot() {
    MemoryStore store = new MemoryStore(false);
    BootRestart restart = new BootRestart(store);

    assertEquals(false, restart.shouldRestartOnBoot());
    assertEquals(false, store.persistedRunning);
    assertEquals(0, store.writes);
  }

  private static void startedServicePersistsRunningFlagAcrossReload() {
    MemoryStore store = new MemoryStore(false);
    BootRestart restart = new BootRestart(store);

    restart.recordStarted();

    assertEquals(true, store.persistedRunning);
    assertEquals(1, store.writes);
    BootRestart reloaded = new BootRestart(store);
    assertEquals(true, reloaded.shouldRestartOnBoot());
  }

  private static void stoppedServiceClearsPersistedFlag() {
    MemoryStore store = new MemoryStore(true);
    BootRestart restart = new BootRestart(store);

    assertEquals(true, restart.shouldRestartOnBoot());
    restart.recordStopped();

    assertEquals(false, store.persistedRunning);
    assertEquals(1, store.writes);
    assertEquals(false, new BootRestart(store).shouldRestartOnBoot());
  }

  private static void rejectsNullStore() {
    try {
      new BootRestart(null);
      throw new AssertionError("expected NullPointerException");
    } catch (NullPointerException expected) {
      // expected
    }
  }

  private static final class MemoryStore implements BootRestart.Store {
    boolean persistedRunning;
    int writes;

    MemoryStore(boolean initialRunning) {
      this.persistedRunning = initialRunning;
    }

    @Override
    public boolean wasRunning() {
      return persistedRunning;
    }

    @Override
    public void persistRunning(boolean running) {
      persistedRunning = running;
      writes++;
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
