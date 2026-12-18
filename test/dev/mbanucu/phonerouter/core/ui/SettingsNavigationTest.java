package dev.mbanucu.phonerouter.core.ui;

/** JVM tests for Settings list/subpage navigation. */
public final class SettingsNavigationTest {
  public static void main(String[] args) {
    startsOnList();
    opensEachSectionSubpage();
    backReturnsToList();
    rejectsNullPage();
    System.out.println("PASS SettingsNavigationTest");
  }

  private static void startsOnList() {
    SettingsNavigation navigation = new SettingsNavigation();

    assertEquals(SettingsNavigation.Page.LIST, navigation.page());
  }

  private static void opensEachSectionSubpage() {
    SettingsNavigation navigation = new SettingsNavigation();
    for (SettingsNavigation.Page page : SettingsNavigation.Page.values()) {
      if (page == SettingsNavigation.Page.LIST) {
        continue;
      }
      navigation.open(page);
      assertEquals(page, navigation.page());
      assertEquals(false, page.label().isBlank());
    }
  }

  private static void backReturnsToList() {
    SettingsNavigation navigation = new SettingsNavigation();
    navigation.open(SettingsNavigation.Page.DANGER);

    assertEquals(SettingsNavigation.Page.LIST, navigation.back());
    assertEquals(SettingsNavigation.Page.LIST, navigation.page());

    navigation.open(SettingsNavigation.Page.RELIABILITY);
    navigation.showList();
    assertEquals(SettingsNavigation.Page.LIST, navigation.page());
  }

  private static void rejectsNullPage() {
    SettingsNavigation navigation = new SettingsNavigation();
    try {
      navigation.open(null);
      throw new AssertionError("expected NullPointerException");
    } catch (NullPointerException expected) {
      // expected
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
