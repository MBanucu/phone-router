package dev.mbanucu.phonerouter.core.ui;

import java.util.Optional;

/** JVM tests for the Providers list -> detail navigation state. */
public final class ProvidersNavigationTest {
  public static void main(String[] args) {
    startsOnListAndNavigatesDetail();
    backReturnsToListAndClearsSelection();
    rejectsBlankProviderNames();
    System.out.println("PASS ProvidersNavigationTest");
  }

  private static void startsOnListAndNavigatesDetail() {
    ProvidersNavigation navigation = new ProvidersNavigation();

    assertEquals(ProvidersNavigation.Page.LIST, navigation.page());
    assertEquals(Optional.empty(), navigation.provider());

    navigation.showDetail(" pinggy ");
    assertEquals(ProvidersNavigation.Page.DETAIL, navigation.page());
    assertEquals(Optional.of("pinggy"), navigation.provider());
  }

  private static void backReturnsToListAndClearsSelection() {
    ProvidersNavigation navigation = new ProvidersNavigation();
    navigation.showDetail("cloudflare-quick");

    assertEquals(ProvidersNavigation.Page.LIST, navigation.back());
    assertEquals(ProvidersNavigation.Page.LIST, navigation.page());
    assertEquals(Optional.empty(), navigation.provider());
  }

  private static void rejectsBlankProviderNames() {
    ProvidersNavigation navigation = new ProvidersNavigation();
    assertThrows(IllegalArgumentException.class, () -> navigation.showDetail(" "));
    assertThrows(NullPointerException.class, () -> navigation.showDetail(null));
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
