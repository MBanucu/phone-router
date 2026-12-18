package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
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
}
