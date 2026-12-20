package dev.mbanucu.phonerouter;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.ui.NavigationViewModel;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** Fixed seven-destination bottom navigation bar with per-screen unread badge counts. */
final class BottomNavigationBar extends LinearLayout {
  interface Listener {
    void onSelected(AppScreen screen);
  }

  private final Map<AppScreen, View> accentBars = new EnumMap<>(AppScreen.class);
  private final Map<AppScreen, TextView> icons = new EnumMap<>(AppScreen.class);
  private final Map<AppScreen, TextView> labels = new EnumMap<>(AppScreen.class);

  BottomNavigationBar(Context context, Listener listener) {
    super(context);
    Objects.requireNonNull(listener, "listener");
    setOrientation(HORIZONTAL);
    setBackgroundColor(AppTheme.HEADER);
    setPadding(0, AppTheme.dp(context, 4), 0, AppTheme.dp(context, 4));
    for (AppScreen screen : AppScreen.values()) {
      addTab(context, screen, listener);
    }
  }

  void render(AppStateSnapshot snapshot, AppScreen active) {
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(active, "active");
    for (AppScreen screen : AppScreen.values()) {
      boolean selected = screen == active;
      labels.get(screen).setText(NavigationViewModel.tabLabel(snapshot, screen));
      int color = selected ? AppTheme.ACCENT : AppTheme.TEXT_MUTED;
      labels.get(screen).setTextColor(color);
      icons.get(screen).setTextColor(color);
      labels.get(screen).setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
      accentBars.get(screen).setVisibility(selected ? VISIBLE : INVISIBLE);
    }
  }

  private void addTab(Context context, AppScreen screen, Listener listener) {
    LinearLayout tab = new LinearLayout(context);
    tab.setOrientation(VERTICAL);
    tab.setGravity(Gravity.CENTER_HORIZONTAL);
    tab.setPadding(0, AppTheme.dp(context, 2), 0, 0);
    tab.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
    tab.setClickable(true);
    tab.setFocusable(true);
    tab.setOnClickListener(view -> listener.onSelected(screen));

    View accent = new View(context);
    accent.setLayoutParams(new LayoutParams(AppTheme.dp(context, 24), AppTheme.dp(context, 2)));
    accent.setBackgroundColor(AppTheme.ACCENT);
    accent.setVisibility(INVISIBLE);
    TextView icon = AppTheme.text(context, iconFor(screen), 16f, AppTheme.TEXT_MUTED, false);
    icon.setGravity(Gravity.CENTER);
    TextView label = AppTheme.text(context, screen.label(), 11f, AppTheme.TEXT_MUTED, false);
    label.setGravity(Gravity.CENTER);
    tab.addView(accent);
    tab.addView(icon);
    tab.addView(label);
    addView(tab);
    accentBars.put(screen, accent);
    icons.put(screen, icon);
    labels.put(screen, label);
  }

  private static String iconFor(AppScreen screen) {
    switch (screen) {
      case STATUS:
        return "\u25C9";
      case GRAPH:
        return "\u25A6";
      case ROUTES:
        return "\u21C4";
      case GADGETS:
        return "\u25A3";
      case PROVIDERS:
        return "\u2601";
      case AUDIT:
        return "\u25A4";
      case SETTINGS:
        return "\u2699";
      default:
        throw new IllegalArgumentException("unknown destination: " + screen);
    }
  }
}
