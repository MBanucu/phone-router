package dev.mbanucu.phonerouter.core;

/** JVM tests for the user-visible restart-on-boot preference. */
public final class BootRestartPreferenceTest {
  public static void main(String[] args) {
    disablingPersistsAcrossReload();
    enablingPersistsAcrossReload();
    rejectsNullStore();
    System.out.println("PASS BootRestartPreferenceTest");
  }

  private static void disablingPersistsAcrossReload() {
    MemoryStore store = new MemoryStore(true);
    BootRestartPreference preference = new BootRestartPreference(store);

    assertEquals(true, preference.isEnabled());
    preference.setEnabled(false);

    assertEquals(false, store.enabled);
    assertEquals(1, store.writes);
    assertEquals(false, new BootRestartPreference(store).isEnabled());
  }

  private static void enablingPersistsAcrossReload() {
    MemoryStore store = new MemoryStore(false);
    BootRestartPreference preference = new BootRestartPreference(store);

    assertEquals(false, preference.isEnabled());
    preference.setEnabled(true);

    assertEquals(true, store.enabled);
    assertEquals(1, store.writes);
    assertEquals(true, new BootRestartPreference(store).isEnabled());
  }

  private static void rejectsNullStore() {
    try {
      new BootRestartPreference(null);
      throw new AssertionError("expected NullPointerException");
    } catch (NullPointerException expected) {
      // expected
    }
  }

  private static final class MemoryStore implements BootRestartPreference.Store {
    boolean enabled;
    int writes;

    MemoryStore(boolean enabled) {
      this.enabled = enabled;
    }

    @Override
    public boolean isEnabled() {
      return enabled;
    }

    @Override
    public void persistEnabled(boolean enabled) {
      this.enabled = enabled;
      writes++;
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
