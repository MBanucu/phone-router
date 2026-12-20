package dev.mbanucu.phonerouter.core.ui;

import java.util.Optional;

/** JVM tests for opening and closing graph block/arrow detail pages. */
public final class GraphDetailNavigationTest {
  public static void main(String[] args) {
    startsOnDiagramAndOpensDetail();
    tappingAnotherTargetReplacesSelection();
    backReturnsToDiagramAndClearsSelection();
    rejectsBlankTargets();
    System.out.println("PASS GraphDetailNavigationTest");
  }

  private static void startsOnDiagramAndOpensDetail() {
    GraphDetailNavigation navigation = new GraphDetailNavigation();

    assertEquals(GraphDetailNavigation.Page.DIAGRAM, navigation.page());
    assertEquals(Optional.empty(), navigation.targetId());

    navigation.showDetail(" service:herdr ");
    assertEquals(GraphDetailNavigation.Page.DETAIL, navigation.page());
    assertEquals(Optional.of("service:herdr"), navigation.targetId());
  }

  private static void tappingAnotherTargetReplacesSelection() {
    GraphDetailNavigation navigation = new GraphDetailNavigation();
    navigation.showDetail("service:herdr");
    navigation.showDetail("conn:resolve:herdr");

    assertEquals(Optional.of("conn:resolve:herdr"), navigation.targetId());
  }

  private static void backReturnsToDiagramAndClearsSelection() {
    GraphDetailNavigation navigation = new GraphDetailNavigation();
    navigation.showDetail("conn:resolve:herdr");

    assertEquals(GraphDetailNavigation.Page.DIAGRAM, navigation.back());
    assertEquals(GraphDetailNavigation.Page.DIAGRAM, navigation.page());
    assertEquals(Optional.empty(), navigation.targetId());
  }

  private static void rejectsBlankTargets() {
    GraphDetailNavigation navigation = new GraphDetailNavigation();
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
