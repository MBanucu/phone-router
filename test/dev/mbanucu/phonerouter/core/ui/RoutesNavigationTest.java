package dev.mbanucu.phonerouter.core.ui;

import java.util.Optional;

/** JVM tests for the Routes list -> detail -> editor navigation state. */
public final class RoutesNavigationTest {
  public static void main(String[] args) {
    startsOnListAndNavigatesDetailEditorCreate();
    backReturnsToDetailFromEditOrListFromCreate();
    rejectsBlankRouteNames();
    System.out.println("PASS RoutesNavigationTest");
  }

  private static void startsOnListAndNavigatesDetailEditorCreate() {
    RoutesNavigation navigation = new RoutesNavigation();

    assertEquals(RoutesNavigation.Page.LIST, navigation.page());
    assertEquals(Optional.empty(), navigation.routeName());
    assertEquals(false, navigation.creating());

    navigation.showDetail(" herdr ");
    assertEquals(RoutesNavigation.Page.DETAIL, navigation.page());
    assertEquals(Optional.of("herdr"), navigation.routeName());
    assertEquals(false, navigation.creating());

    navigation.edit("herdr");
    assertEquals(RoutesNavigation.Page.EDITOR, navigation.page());
    assertEquals(Optional.of("herdr"), navigation.routeName());
    assertEquals(false, navigation.creating());

    navigation.create();
    assertEquals(RoutesNavigation.Page.EDITOR, navigation.page());
    assertEquals(Optional.empty(), navigation.routeName());
    assertEquals(true, navigation.creating());
  }

  private static void backReturnsToDetailFromEditOrListFromCreate() {
    RoutesNavigation navigation = new RoutesNavigation();
    navigation.edit("herdr");

    assertEquals(RoutesNavigation.Page.DETAIL, navigation.back());
    assertEquals(RoutesNavigation.Page.DETAIL, navigation.page());
    assertEquals(Optional.of("herdr"), navigation.routeName());

    assertEquals(RoutesNavigation.Page.LIST, navigation.back());
    assertEquals(RoutesNavigation.Page.LIST, navigation.page());
    assertEquals(Optional.empty(), navigation.routeName());
    assertEquals(RoutesNavigation.Page.LIST, navigation.back());

    navigation.create();
    assertEquals(RoutesNavigation.Page.LIST, navigation.back());
    assertEquals(RoutesNavigation.Page.LIST, navigation.page());
    assertEquals(false, navigation.creating());
  }

  private static void rejectsBlankRouteNames() {
    RoutesNavigation navigation = new RoutesNavigation();
    assertThrows(IllegalArgumentException.class, () -> navigation.showDetail(" "));
    assertThrows(NullPointerException.class, () -> navigation.showDetail(null));
    assertThrows(IllegalArgumentException.class, () -> navigation.edit(""));
    assertThrows(NullPointerException.class, () -> navigation.edit(null));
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
