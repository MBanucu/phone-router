package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the Android-free bottom navigation state and tab labels. */
public final class NavigationViewModelTest {
  public static void main(String[] args) {
    startsOnStatus();
    selectSwitchesScreenAndReportsChange();
    tabLabelsCarryUnreadBadgeCounts();
    changeSummaryHumanizesUnreadChanges();
    rejectsNullScreen();
    System.out.println("PASS NavigationViewModelTest");
  }

  private static void startsOnStatus() {
    NavigationViewModel viewModel = new NavigationViewModel();

    assertEquals(AppScreen.STATUS, viewModel.activeScreen());
  }

  private static void selectSwitchesScreenAndReportsChange() {
    NavigationViewModel viewModel = new NavigationViewModel();

    assertEquals(false, viewModel.select(AppScreen.STATUS));
    assertEquals(true, viewModel.select(AppScreen.ROUTES));
    assertEquals(AppScreen.ROUTES, viewModel.activeScreen());
    assertEquals(false, viewModel.select(AppScreen.ROUTES));
    assertEquals(true, viewModel.select(AppScreen.SETTINGS));
    assertEquals(AppScreen.SETTINGS, viewModel.activeScreen());
  }

  private static void tabLabelsCarryUnreadBadgeCounts() {
    AppStateSnapshot snapshot =
        new AppStateSnapshot(
            true,
            false,
            false,
            ServiceListSnapshot.empty(),
            ProviderQuotaSnapshot.empty(),
            NgrokQuotaMeter.local(
                NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN),
            new TokenManagementView("", Optional.empty(), Optional.empty()),
            List.of(),
            List.of(),
            List.of(),
            Map.of(AppScreen.GADGETS, 2, AppScreen.SETTINGS, 1),
            3,
            NetworkGraph.empty());

    assertEquals("Status", NavigationViewModel.tabLabel(snapshot, AppScreen.STATUS));
    assertEquals("Gadgets (2)", NavigationViewModel.tabLabel(snapshot, AppScreen.GADGETS));
    assertEquals("Settings (1)", NavigationViewModel.tabLabel(snapshot, AppScreen.SETTINGS));
  }

  private static void changeSummaryHumanizesUnreadChanges() {
    AppStateSnapshot none = snapshot(Map.of(), 0);
    assertEquals("No new changes", NavigationViewModel.changeSummary(none));

    AppStateSnapshot single = snapshot(Map.of(AppScreen.STATUS, 1), 1);
    assertEquals("1 new change on Status", NavigationViewModel.changeSummary(single));

    AppStateSnapshot sameScreen = snapshot(Map.of(AppScreen.ROUTES, 3), 3);
    assertEquals("3 new changes on Routes", NavigationViewModel.changeSummary(sameScreen));

    AppStateSnapshot multiple = snapshot(Map.of(AppScreen.STATUS, 1, AppScreen.SETTINGS, 2), 3);
    assertEquals(
        "3 new changes: 1 on Status, 2 on Settings", NavigationViewModel.changeSummary(multiple));
  }

  private static AppStateSnapshot snapshot(Map<AppScreen, Integer> unread, int sequence) {
    return new AppStateSnapshot(
        true,
        false,
        false,
        ServiceListSnapshot.empty(),
        ProviderQuotaSnapshot.empty(),
        NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN),
        new TokenManagementView("", Optional.empty(), Optional.empty()),
        List.of(),
        List.of(),
        List.of(),
        unread,
        sequence,
        NetworkGraph.empty());
  }

  private static void rejectsNullScreen() {
    NavigationViewModel viewModel = new NavigationViewModel();
    assertThrows(NullPointerException.class, () -> viewModel.select(null));
    assertThrows(
        NullPointerException.class, () -> NavigationViewModel.tabLabel(null, AppScreen.STATUS));
    assertThrows(
        NullPointerException.class,
        () -> NavigationViewModel.tabLabel(AppStateSnapshotTestSupport.empty(), null));
    assertThrows(NullPointerException.class, () -> NavigationViewModel.changeSummary(null));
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
