package dev.mbanucu.phonerouter;

import android.content.Context;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.ui.RouteCandidateView;
import dev.mbanucu.phonerouter.core.ui.RouteDetailView;
import dev.mbanucu.phonerouter.core.ui.RouteEditorViewModel;
import dev.mbanucu.phonerouter.core.ui.RouteHealthState;
import dev.mbanucu.phonerouter.core.ui.RouteListTile;
import dev.mbanucu.phonerouter.core.ui.RouteListView;
import dev.mbanucu.phonerouter.core.ui.RoutesNavigation;
import dev.mbanucu.phonerouter.core.ui.RoutesViewModel;
import dev.mbanucu.phonerouter.core.ui.ServiceListSnapshot;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Routes screen with list tiles only, a detail page with candidates/health and a grouped editor;
 * all data refreshes from the shared app state snapshot while list/detail are visible.
 */
final class RoutesPanel extends LinearLayout {
  interface Actions {
    String rotateEndpoint(String routeName);
  }

  private final RouteEditorViewModel editorViewModel;
  private final RoutesViewModel viewModel = new RoutesViewModel();
  private final RoutesNavigation navigation = new RoutesNavigation();
  private final Actions actions;
  private final LinearLayout page;
  private ServiceListSnapshot lastServices = ServiceListSnapshot.empty();
  private long lastNow = System.currentTimeMillis();
  private boolean running;

  RoutesPanel(Context context, RouteEditorViewModel editorViewModel, Actions actions) {
    super(context);
    this.editorViewModel = Objects.requireNonNull(editorViewModel, "editorViewModel");
    this.actions = Objects.requireNonNull(actions, "actions");
    setOrientation(VERTICAL);
    page = new LinearLayout(context);
    page.setOrientation(VERTICAL);
    addView(page);
    viewModel.replace(lastServices, editorViewModel.listedRoutes());
    renderList(lastNow);
  }

  void showDetail(String routeName) {
    navigation.showDetail(routeName);
    renderDetail(routeName, lastNow);
  }

  void showCreate() {
    editorViewModel.beginCreate();
    navigation.create();
    renderEditor();
  }

  void refresh(AppStateSnapshot snapshot, long now) {
    Objects.requireNonNull(snapshot, "snapshot");
    ServiceListSnapshot services = snapshot.services();
    boolean servicesChanged = !lastServices.equals(services);
    lastServices = services;
    running = snapshot.running();
    lastNow = now;
    if (servicesChanged) {
      editorViewModel.refresh();
      viewModel.replace(lastServices, editorViewModel.listedRoutes());
    }
    if (navigation.page() == RoutesNavigation.Page.LIST) {
      renderList(now);
    } else if (navigation.page() == RoutesNavigation.Page.DETAIL) {
      renderDetail(navigation.routeName().orElse(""), now);
    }
  }

  private void renderList(long now) {
    page.removeAllViews();
    RouteListView view = viewModel.list(now);
    LinearLayout header = new LinearLayout(getContext());
    header.setOrientation(HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout heading = new LinearLayout(getContext());
    heading.setOrientation(VERTICAL);
    heading.addView(AppTheme.headline(getContext(), view.countLabel()));
    heading.addView(AppTheme.body(getContext(), "Stable name \u2192 current endpoint"));
    header.addView(
        heading, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    Button addButton =
        AppTheme.button(
            getContext(),
            "+ Route",
            AppTheme.BUTTON,
            clicked -> {
              editorViewModel.beginCreate();
              navigation.create();
              renderEditor();
            });
    header.addView(addButton);
    page.addView(header);
    if (view.empty()) {
      TextView empty = AppTheme.body(getContext(), view.emptyText());
      empty.setPadding(0, AppTheme.dp(getContext(), 16), 0, 0);
      page.addView(empty);
      TextView hint =
          AppTheme.text(
              getContext(),
              "A fresh install starts empty \u2014 routes appear only when you or a gadget create"
                  + " them.",
              12f,
              AppTheme.TEXT_MUTED,
              false);
      hint.setPadding(0, AppTheme.dp(getContext(), 6), 0, 0);
      page.addView(hint);
      return;
    }
    for (RouteListTile item : view.tiles()) {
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
      tileParams.bottomMargin = AppTheme.dp(getContext(), 12);
      tile.setLayoutParams(tileParams);
      TextView dot = AppTheme.text(getContext(), "\u25CF", 14f, healthColor(item.health()), false);
      tile.addView(dot);
      LinearLayout textColumn = new LinearLayout(getContext());
      textColumn.setOrientation(VERTICAL);
      LinearLayout.LayoutParams columnParams =
          new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      columnParams.leftMargin = AppTheme.dp(getContext(), 12);
      tile.addView(textColumn, columnParams);
      LinearLayout titleRow = new LinearLayout(getContext());
      titleRow.setOrientation(HORIZONTAL);
      titleRow.setGravity(Gravity.CENTER_VERTICAL);
      titleRow.addView(AppTheme.text(getContext(), item.name(), 16f, AppTheme.TEXT_PRIMARY, true));
      TextView pill =
          AppTheme.pill(getContext(), item.health().label(), healthColor(item.health()));
      LinearLayout.LayoutParams pillParams =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      pillParams.leftMargin = AppTheme.dp(getContext(), 8);
      titleRow.addView(pill, pillParams);
      textColumn.addView(titleRow);
      textColumn.addView(AppTheme.body(getContext(), item.summary()));
      tile.addView(AppTheme.text(getContext(), "\u203A", 20f, AppTheme.TEXT_MUTED, false));
      tile.setClickable(true);
      tile.setFocusable(true);
      tile.setOnClickListener(clicked -> {
        navigation.showDetail(item.name());
        renderDetail(item.name(), lastNow);
      });
      page.addView(tile);
    }
  }

  private void renderDetail(String name, long now) {
    page.removeAllViews();
    Optional<RouteDetailView> found = viewModel.detail(name, now);
    if (found.isEmpty()) {
      navigation.showList();
      renderList(now);
      return;
    }
    RouteDetailView detail = found.get();
    TextView back = AppTheme.text(getContext(), "\u2039 Routes", 13f, AppTheme.ACCENT, true);
    back.setClickable(true);
    back.setOnClickListener(clicked -> {
      navigation.showList();
      renderList(lastNow);
    });
    page.addView(back);

    LinearLayout header = new LinearLayout(getContext());
    header.setOrientation(HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(0, AppTheme.dp(getContext(), 10), 0, AppTheme.dp(getContext(), 8));
    header.addView(AppTheme.text(getContext(), "\u25CF", 14f, healthColor(detail.health()), false));
    LinearLayout titleColumn = new LinearLayout(getContext());
    titleColumn.setOrientation(VERTICAL);
    LinearLayout.LayoutParams titleParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    titleParams.leftMargin = AppTheme.dp(getContext(), 10);
    titleColumn.addView(AppTheme.headline(getContext(), detail.name()));
    titleColumn.addView(AppTheme.body(getContext(), detail.subtitle()));
    header.addView(titleColumn, titleParams);
    if (detail.configured()) {
      Button editButton =
          AppTheme.button(
              getContext(), "Edit", AppTheme.BUTTON, clicked -> beginEdit(detail.name()));
      header.addView(editButton);
    }
    page.addView(header);

    LinearLayout info = AppTheme.card(getContext());
    addInfoRow(info, "Current endpoint", detail.endpoint());
    addInfoRow(info, "Generation", detail.generation());
    addInfoRow(info, "Provider", detail.provider());
    addInfoRow(info, "Upstream", detail.upstream());
    addInfoRow(info, "Endpoint expires", detail.expiry());
    addInfoRow(info, "Health", detail.health().label());
    page.addView(info);

    LinearLayout candidatesCard = AppTheme.card(getContext());
    candidatesCard.addView(
        AppTheme.text(getContext(), "Resolution candidates", 16f, AppTheme.TEXT_PRIMARY, true));
    candidatesCard.addView(
        AppTheme.body(getContext(), "Ranked best-first; clients probe and fall back."));
    List<RouteCandidateView> candidates = detail.candidates();
    if (candidates.isEmpty()) {
      candidatesCard.addView(AppTheme.body(getContext(), "No resolution candidates yet"));
    } else {
      for (RouteCandidateView candidate : candidates) {
        addCandidateRow(candidatesCard, candidate);
      }
    }
    page.addView(candidatesCard);

    LinearLayout actionRow = new LinearLayout(getContext());
    actionRow.setOrientation(HORIZONTAL);
    int gap = AppTheme.dp(getContext(), 8);
    Button rotate =
        AppTheme.button(
            getContext(),
            "Rotate endpoint now",
            AppTheme.BUTTON,
            clicked -> showMessage(actions.rotateEndpoint(detail.name())));
    LinearLayout.LayoutParams rotateParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    rotateParams.rightMargin = gap;
    actionRow.addView(rotate, rotateParams);
    Button testResolve =
        AppTheme.button(
            getContext(),
            "Test resolve",
            AppTheme.BUTTON,
            clicked ->
                showMessage(
                    running
                        ? viewModel.resolvePreview(detail.name(), lastNow)
                        : "Start the service first"));
    actionRow.addView(
        testResolve, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    page.addView(actionRow);
  }

  private void renderEditor() {
    page.removeAllViews();
    String backLabel =
        navigation.creating()
            ? "\u2039 Routes"
            : "\u2039 " + navigation.routeName().orElse("Routes");
    TextView back = AppTheme.text(getContext(), backLabel, 13f, AppTheme.ACCENT, true);
    back.setClickable(true);
    back.setOnClickListener(clicked -> backFromEditor());
    page.addView(back);
    page.addView(
        AppTheme.headline(getContext(), navigation.creating() ? "New route" : "Edit route"));
    TextView subtitle =
        AppTheme.body(
            getContext(), "13 fields, four groups. Basics open; the rest only when you need them.");
    subtitle.setPadding(0, AppTheme.dp(getContext(), 4), 0, AppTheme.dp(getContext(), 12));
    page.addView(subtitle);
    page.addView(
        new RouteEditorPanel(
            getContext(),
            editorViewModel,
            new RouteEditorPanel.Listener() {
              @Override
              public void saved(String routeName) {
                viewModel.replace(lastServices, editorViewModel.listedRoutes());
                navigation.showDetail(routeName);
                renderDetail(routeName, lastNow);
              }

              @Override
              public void deleted(String routeName) {
                viewModel.replace(lastServices, editorViewModel.listedRoutes());
                navigation.showList();
                renderList(lastNow);
              }
            }));
  }

  private void beginEdit(String name) {
    editorViewModel.beginEdit(name);
    if (!editorViewModel.errors().isEmpty()) {
      showMessage(String.join("\n", editorViewModel.errors()));
      return;
    }
    navigation.edit(name);
    renderEditor();
  }

  private void backFromEditor() {
    RoutesNavigation.Page target = navigation.back();
    if (target == RoutesNavigation.Page.DETAIL) {
      renderDetail(navigation.routeName().orElse(""), lastNow);
    } else {
      renderList(lastNow);
    }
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

  private void addCandidateRow(LinearLayout card, RouteCandidateView candidate) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, AppTheme.dp(getContext(), 7), 0, AppTheme.dp(getContext(), 7));
    row.addView(
        AppTheme.text(
            getContext(),
            candidate.rank() + " \u00b7 " + candidate.kindLabel(),
            13f,
            AppTheme.TEXT_MUTED,
            false));
    TextView address =
        AppTheme.text(getContext(), candidate.address(), 13f, AppTheme.TEXT_PRIMARY, false);
    address.setGravity(Gravity.END);
    LinearLayout.LayoutParams addressParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    addressParams.leftMargin = AppTheme.dp(getContext(), 12);
    row.addView(address, addressParams);
    card.addView(row);
  }

  private static int healthColor(RouteHealthState health) {
    return switch (health) {
      case HEALTHY -> AppTheme.GREEN;
      case UNHEALTHY, EXPIRED -> AppTheme.RED;
      case LOCAL_ONLY -> AppTheme.ACCENT;
      case UNKNOWN, NO_ENDPOINT -> AppTheme.AMBER;
    };
  }

  private void showMessage(String message) {
    if (message == null || message.isBlank()) {
      return;
    }
    Toast.makeText(getContext(), message, Toast.LENGTH_SHORT).show();
  }
}
