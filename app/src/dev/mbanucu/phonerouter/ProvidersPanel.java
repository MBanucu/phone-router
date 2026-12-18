package dev.mbanucu.phonerouter;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.ui.ProviderAuditEntries;
import dev.mbanucu.phonerouter.core.ui.ProviderDetailView;
import dev.mbanucu.phonerouter.core.ui.ProviderHealthEvent;
import dev.mbanucu.phonerouter.core.ui.ProviderInfoRow;
import dev.mbanucu.phonerouter.core.ui.ProviderListTile;
import dev.mbanucu.phonerouter.core.ui.ProviderListView;
import dev.mbanucu.phonerouter.core.ui.ProviderPoolState;
import dev.mbanucu.phonerouter.core.ui.ProviderRouteView;
import dev.mbanucu.phonerouter.core.ui.ProvidersNavigation;
import dev.mbanucu.phonerouter.core.ui.ProvidersViewModel;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Providers screen: clickable pool tiles only with per-provider quota/usage, and a detail page with
 * overview, serving routes, observed health history, configuration and provider actions.
 */
final class ProvidersPanel extends LinearLayout {
  interface Actions {
    void copyText(String label, String text);

    List<AuditEntry> auditEntries(String provider, List<String> relatedServices);

    void openRoutes();
  }

  private final Actions actions;
  private final ProvidersViewModel viewModel = new ProvidersViewModel();
  private final ProvidersNavigation navigation = new ProvidersNavigation();
  private final ScrollView scroll;
  private final LinearLayout page;

  ProvidersPanel(Context context, Actions actions) {
    super(context);
    this.actions = Objects.requireNonNull(actions, "actions");
    setOrientation(VERTICAL);
    setBackgroundColor(AppTheme.BACKGROUND);
    scroll = new ScrollView(getContext());
    scroll.setFillViewport(true);
    scroll.setLayoutParams(
        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    page = new LinearLayout(context);
    page.setOrientation(VERTICAL);
    int pagePaddingX = AppTheme.dp(context, 16);
    page.setPadding(pagePaddingX, AppTheme.dp(context, 4), pagePaddingX, AppTheme.dp(context, 24));
    scroll.addView(page);
    addView(scroll);
    renderList();
  }

  void refresh(AppStateSnapshot snapshot, long now) {
    Objects.requireNonNull(snapshot, "snapshot");
    viewModel.replace(snapshot, now);
    if (navigation.page() == ProvidersNavigation.Page.LIST) {
      renderList();
    } else if (navigation.page() == ProvidersNavigation.Page.DETAIL) {
      renderDetail(navigation.provider().orElse(""));
    }
  }

  void showDetail(String provider) {
    navigation.showDetail(provider);
    scroll.scrollTo(0, 0);
    renderDetail(provider);
  }

  private void renderList() {
    page.removeAllViews();
    ProviderListView view = viewModel.list();
    LinearLayout heading = new LinearLayout(getContext());
    heading.setOrientation(VERTICAL);
    heading.addView(AppTheme.headline(getContext(), view.countLabel()));
    heading.addView(
        AppTheme.body(
            getContext(),
            "Ephemeral-tunnel pool \u00b7 quota and usage per provider \u00b7 tap a provider for"
                + " details"));
    page.addView(heading);
    if (view.empty()) {
      TextView empty = AppTheme.body(getContext(), view.emptyText());
      empty.setPadding(0, AppTheme.dp(getContext(), 12), 0, 0);
      page.addView(empty);
    }
    int gap = AppTheme.dp(getContext(), 12);
    for (ProviderListTile item : view.tiles()) {
      LinearLayout tile = new LinearLayout(getContext());
      tile.setOrientation(HORIZONTAL);
      tile.setGravity(Gravity.CENTER_VERTICAL);
      int padding = AppTheme.dp(getContext(), 16);
      tile.setPadding(padding, padding, padding, padding);
      tile.setBackground(
          AppTheme.rounded(getContext(), AppTheme.SURFACE, AppTheme.SURFACE_BORDER, 16));
      LinearLayout.LayoutParams tileParams =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      tileParams.topMargin = gap;
      tile.setLayoutParams(tileParams);
      tile.addView(AppTheme.text(getContext(), "\u25CF", 14f, stateColor(item.state()), false));
      LinearLayout textColumn = new LinearLayout(getContext());
      textColumn.setOrientation(VERTICAL);
      LinearLayout.LayoutParams columnParams =
          new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      columnParams.leftMargin = AppTheme.dp(getContext(), 12);
      tile.addView(textColumn, columnParams);
      LinearLayout titleRow = new LinearLayout(getContext());
      titleRow.setOrientation(HORIZONTAL);
      titleRow.setGravity(Gravity.CENTER_VERTICAL);
      titleRow.addView(AppTheme.text(getContext(), item.title(), 16f, AppTheme.TEXT_PRIMARY, true));
      if ("control plane".equals(item.role())) {
        TextView role = AppTheme.pill(getContext(), item.role(), AppTheme.ACCENT);
        LinearLayout.LayoutParams roleParams =
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        roleParams.leftMargin = AppTheme.dp(getContext(), 8);
        titleRow.addView(role, roleParams);
      }
      TextView pill = AppTheme.pill(getContext(), item.state().label(), stateColor(item.state()));
      LinearLayout.LayoutParams pillParams =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      pillParams.leftMargin = AppTheme.dp(getContext(), 8);
      titleRow.addView(pill, pillParams);
      textColumn.addView(titleRow);
      textColumn.addView(AppTheme.body(getContext(), item.summary()));
      textColumn.addView(
          AppTheme.text(getContext(), item.usage(), 12f, AppTheme.TEXT_MUTED, false));
      if (item.hasQuotaMeter()) {
        textColumn.addView(createMeter(item.quotaPermille()));
      }
      tile.addView(AppTheme.text(getContext(), "\u203A", 20f, AppTheme.TEXT_MUTED, false));
      tile.setClickable(true);
      tile.setFocusable(true);
      tile.setOnClickListener(clicked -> {
        scroll.scrollTo(0, 0);
        navigation.showDetail(item.provider());
        renderDetail(item.provider());
      });
      page.addView(tile);
    }

    TextView note =
        AppTheme.text(
            getContext(),
            "Tiles are navigation only \u2014 health, lifetime, quota detail and actions live on"
                + " each provider's page.",
            12f,
            AppTheme.TEXT_MUTED,
            false);
    note.setPadding(0, AppTheme.dp(getContext(), 12), 0, 0);
    page.addView(note);
  }

  private void renderDetail(String provider) {
    page.removeAllViews();
    Optional<ProviderDetailView> found = viewModel.detail(provider);
    if (found.isEmpty()) {
      navigation.showList();
      renderList();
      return;
    }
    ProviderDetailView detail = found.get();
    TextView back = AppTheme.text(getContext(), "\u2039 Providers", 13f, AppTheme.ACCENT, true);
    back.setClickable(true);
    back.setOnClickListener(clicked -> {
      scroll.scrollTo(0, 0);
      navigation.back();
      renderList();
    });
    page.addView(back);

    LinearLayout header = new LinearLayout(getContext());
    header.setOrientation(HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(0, AppTheme.dp(getContext(), 10), 0, AppTheme.dp(getContext(), 8));
    header.addView(AppTheme.text(getContext(), "\u25CF", 14f, stateColor(detail.state()), false));
    LinearLayout titleColumn = new LinearLayout(getContext());
    titleColumn.setOrientation(VERTICAL);
    LinearLayout.LayoutParams titleParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    titleParams.leftMargin = AppTheme.dp(getContext(), 10);
    titleColumn.addView(AppTheme.headline(getContext(), detail.title()));
    titleColumn.addView(AppTheme.body(getContext(), detail.subtitle()));
    header.addView(titleColumn, titleParams);
    header.addView(AppTheme.pill(getContext(), detail.state().label(), stateColor(detail.state())));
    page.addView(header);

    if (!detail.degradedNotice().isBlank()) {
      LinearLayout degraded = AppTheme.card(getContext());
      degraded.addView(AppTheme.sectionLabel(getContext(), "Degraded"));
      TextView notice =
          AppTheme.text(getContext(), detail.degradedNotice(), 13f, AppTheme.AMBER, false);
      degraded.addView(notice);
      page.addView(degraded);
    }

    addInfoCard("Overview", detail.overview());

    LinearLayout quotaCard = AppTheme.card(getContext());
    quotaCard.addView(
        AppTheme.text(getContext(), "Quota & usage", 16f, AppTheme.TEXT_PRIMARY, true));
    for (ProviderInfoRow row : detail.quotaUsage()) {
      addInfoRow(quotaCard, row.label(), row.value());
    }
    if (detail.hasQuotaMeter()) {
      quotaCard.addView(createMeter(detail.quotaPermille()));
    }
    page.addView(quotaCard);

    LinearLayout servingCard = AppTheme.card(getContext());
    servingCard.addView(
        AppTheme.text(getContext(), "Serving now", 16f, AppTheme.TEXT_PRIMARY, true));
    if (detail.serving().isEmpty()) {
      servingCard.addView(
          AppTheme.body(getContext(), "Nothing running through this provider right now"));
    } else {
      for (ProviderRouteView route : detail.serving()) {
        addInfoRow(servingCard, route.name(), route.summary());
      }
    }
    if (!detail.configuredRoutes().isEmpty()) {
      servingCard.addView(AppTheme.sectionLabel(getContext(), "Routes using this provider"));
      for (ProviderRouteView route : detail.configuredRoutes()) {
        addInfoRow(servingCard, route.name(), route.summary());
      }
    }
    page.addView(servingCard);

    LinearLayout healthCard = AppTheme.card(getContext());
    healthCard.addView(
        AppTheme.text(
            getContext(), "Health history & selection", 16f, AppTheme.TEXT_PRIMARY, true));
    for (ProviderInfoRow row : detail.healthSelection()) {
      addInfoRow(healthCard, row.label(), row.value());
    }
    healthCard.addView(AppTheme.sectionLabel(getContext(), "Health history"));
    if (detail.healthHistory().isEmpty()) {
      healthCard.addView(AppTheme.body(getContext(), "No health changes observed yet"));
    } else {
      for (ProviderHealthEvent event : detail.healthHistory()) {
        addInfoRow(
            healthCard,
            Instant.ofEpochMilli(event.observedAt()).toString(),
            event.health().wireValue());
      }
    }
    page.addView(healthCard);

    addInfoCard("Configuration", detail.configuration());

    LinearLayout actionRow = new LinearLayout(getContext());
    actionRow.setOrientation(HORIZONTAL);
    LinearLayout.LayoutParams actionRowParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    actionRowParams.topMargin = AppTheme.dp(getContext(), 4);
    actionRow.setLayoutParams(actionRowParams);
    int gap = AppTheme.dp(getContext(), 8);
    Button copy =
        AppTheme.button(
            getContext(),
            "Copy last hostname",
            AppTheme.BUTTON,
            clicked -> actions.copyText("phone-router provider hostname", detail.lastHostname()));
    copy.setEnabled(!detail.lastHostname().isBlank());
    LinearLayout.LayoutParams copyParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    copyParams.rightMargin = gap;
    actionRow.addView(copy, copyParams);
    Button routes =
        AppTheme.button(
            getContext(), "View routes", AppTheme.BUTTON, clicked -> actions.openRoutes());
    actionRow.addView(
        routes, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    page.addView(actionRow);

    Button audit =
        AppTheme.button(
            getContext(),
            "Audit entries",
            AppTheme.BUTTON,
            clicked -> {
              List<AuditEntry> entries =
                  actions.auditEntries(detail.provider(), detail.relatedServices());
              new AlertDialog.Builder(getContext())
                  .setTitle("Audit entries")
                  .setMessage(ProviderAuditEntries.render(entries))
                  .setPositiveButton("Close", null)
                  .show();
            });
    LinearLayout.LayoutParams auditParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    auditParams.topMargin = gap;
    auditParams.bottomMargin = AppTheme.dp(getContext(), 8);
    page.addView(audit, auditParams);
  }

  private void addInfoCard(String title, List<ProviderInfoRow> rows) {
    LinearLayout card = AppTheme.card(getContext());
    card.addView(AppTheme.text(getContext(), title, 16f, AppTheme.TEXT_PRIMARY, true));
    for (ProviderInfoRow row : rows) {
      addInfoRow(card, row.label(), row.value());
    }
    page.addView(card);
  }

  private ProgressBar createMeter(int permille) {
    ProgressBar meter =
        new ProgressBar(getContext(), null, android.R.attr.progressBarStyleHorizontal);
    meter.setMax(10_000);
    meter.setProgress(permille);
    meter.setProgressTintList(ColorStateList.valueOf(AppTheme.ACCENT));
    meter.setProgressBackgroundTintList(ColorStateList.valueOf(AppTheme.SURFACE_ALT));
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, AppTheme.dp(getContext(), 8));
    params.topMargin = AppTheme.dp(getContext(), 8);
    meter.setLayoutParams(params);
    return meter;
  }

  private void addInfoRow(LinearLayout card, String label, String value) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, AppTheme.dp(getContext(), 6), 0, AppTheme.dp(getContext(), 6));
    row.addView(AppTheme.text(getContext(), label, 12f, AppTheme.TEXT_MUTED, false));
    TextView valueView = AppTheme.text(getContext(), value, 13f, AppTheme.TEXT_PRIMARY, false);
    valueView.setGravity(Gravity.END);
    LinearLayout.LayoutParams valueParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    valueParams.leftMargin = AppTheme.dp(getContext(), 12);
    row.addView(valueView, valueParams);
    card.addView(row);
  }

  private static int stateColor(ProviderPoolState state) {
    return switch (state) {
      case ACTIVE -> AppTheme.GREEN;
      case DEGRADED -> AppTheme.AMBER;
      case STANDBY, NOT_CONFIGURED -> AppTheme.TEXT_MUTED;
    };
  }
}
