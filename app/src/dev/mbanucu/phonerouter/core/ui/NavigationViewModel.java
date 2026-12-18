package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Android-free bottom navigation state and label rendering with per-screen unread badges. */
public final class NavigationViewModel {
  private AppScreen activeScreen = AppScreen.STATUS;

  public AppScreen activeScreen() {
    return activeScreen;
  }

  /** Selects a destination; true when the visible screen changed. */
  public boolean select(AppScreen screen) {
    AppScreen required = Objects.requireNonNull(screen, "screen");
    if (required == activeScreen) {
      return false;
    }
    activeScreen = required;
    return true;
  }

  public static String tabLabel(AppStateSnapshot snapshot, AppScreen screen) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(screen, "screen");
    int unread = snapshot.unreadCount(screen);
    return unread > 0 ? screen.label() + " (" + unread + ")" : screen.label();
  }

  /** Human summary of unread changes for the global badge. */
  public static String changeSummary(AppStateSnapshot snapshot) {
    AppStateSnapshot state = Objects.requireNonNull(snapshot, "snapshot");
    int total = state.totalUnreadChanges();
    if (total == 0) {
      return "No new changes";
    }
    List<AppScreen> screens = new ArrayList<>();
    for (AppScreen screen : AppScreen.values()) {
      if (state.unreadCount(screen) > 0) {
        screens.add(screen);
      }
    }
    if (screens.size() == 1) {
      return total + (total == 1 ? " new change on " : " new changes on ") + screens.get(0).label();
    }
    List<String> parts = new ArrayList<>();
    for (AppScreen screen : screens) {
      parts.add(state.unreadCount(screen) + " on " + screen.label());
    }
    return total + " new changes: " + String.join(", ", parts);
  }
}
