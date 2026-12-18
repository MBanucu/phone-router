package dev.mbanucu.phonerouter.core.ui;

import java.util.Optional;

/** JVM tests for the Gadgets list -> detail -> create/reveal navigation state. */
public final class GadgetsNavigationTest {
  public static void main(String[] args) {
    startsOnListAndNavigatesDetailCreateReveal();
    backReturnsToTheListFromEveryChildPage();
    rejectsBlankGadgetNames();
    System.out.println("PASS GadgetsNavigationTest");
  }

  private static void startsOnListAndNavigatesDetailCreateReveal() {
    GadgetsNavigation navigation = new GadgetsNavigation();

    assertEquals(GadgetsNavigation.Page.LIST, navigation.page());
    assertEquals(Optional.empty(), navigation.gadgetName());
    assertEquals(false, navigation.creating());

    navigation.showDetail(" phone-herdr ");
    assertEquals(GadgetsNavigation.Page.DETAIL, navigation.page());
    assertEquals(Optional.of("phone-herdr"), navigation.gadgetName());
    assertEquals(false, navigation.creating());

    navigation.create();
    assertEquals(GadgetsNavigation.Page.CREATE, navigation.page());
    assertEquals(Optional.empty(), navigation.gadgetName());
    assertEquals(true, navigation.creating());

    navigation.showReveal("ci-runner");
    assertEquals(GadgetsNavigation.Page.REVEAL, navigation.page());
    assertEquals(Optional.of("ci-runner"), navigation.gadgetName());
    assertEquals(true, navigation.creating());
  }

  private static void backReturnsToTheListFromEveryChildPage() {
    GadgetsNavigation navigation = new GadgetsNavigation();
    navigation.showDetail("phone-herdr");
    assertEquals(GadgetsNavigation.Page.LIST, navigation.back());
    assertEquals(GadgetsNavigation.Page.LIST, navigation.page());
    assertEquals(Optional.empty(), navigation.gadgetName());

    navigation.create();
    assertEquals(GadgetsNavigation.Page.LIST, navigation.back());
    assertEquals(GadgetsNavigation.Page.LIST, navigation.page());
    assertEquals(false, navigation.creating());

    navigation.showReveal("ci-runner");
    assertEquals(GadgetsNavigation.Page.LIST, navigation.back());
    assertEquals(GadgetsNavigation.Page.LIST, navigation.page());
    assertEquals(Optional.empty(), navigation.gadgetName());
  }

  private static void rejectsBlankGadgetNames() {
    GadgetsNavigation navigation = new GadgetsNavigation();
    assertThrows(IllegalArgumentException.class, () -> navigation.showDetail(" "));
    assertThrows(NullPointerException.class, () -> navigation.showDetail(null));
    assertThrows(IllegalArgumentException.class, () -> navigation.showReveal(""));
    assertThrows(NullPointerException.class, () -> navigation.showReveal(null));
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
