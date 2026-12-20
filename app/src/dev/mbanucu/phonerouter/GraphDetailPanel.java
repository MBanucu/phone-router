package dev.mbanucu.phonerouter;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.graph.GraphState;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.ui.GraphAccessibility;
import dev.mbanucu.phonerouter.core.ui.GraphDetailField;
import dev.mbanucu.phonerouter.core.ui.GraphDetailLink;
import dev.mbanucu.phonerouter.core.ui.GraphDetailNavigation;
import dev.mbanucu.phonerouter.core.ui.GraphDetailPage;
import dev.mbanucu.phonerouter.core.ui.GraphDetailSection;
import dev.mbanucu.phonerouter.core.ui.GraphDetailViewModel;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Detail page for one tapped graph block or connection arrow with back and related-target taps. */
final class GraphDetailPanel extends ScrollView {
  interface Listener {
    void onBack();
  }

  private final Listener listener;
  private final GraphDetailViewModel viewModel = new GraphDetailViewModel();
  private final GraphDetailNavigation navigation = new GraphDetailNavigation();
  private final LinearLayout page;
  private NetworkGraph graph = new NetworkGraph(0L, List.of(), List.of());

  GraphDetailPanel(Context context, Listener listener) {
    super(context);
    this.listener = Objects.requireNonNull(listener, "listener");
    setFillViewport(true);
    setBackgroundColor(AppTheme.BACKGROUND);
    page = new LinearLayout(context);
    page.setOrientation(LinearLayout.VERTICAL);
    int paddingX = AppTheme.dp(context, 16);
    page.setPadding(paddingX, AppTheme.dp(context, 4), paddingX, AppTheme.dp(context, 24));
    addView(page);
  }

  boolean open(NetworkGraph graph, String targetId) {
    this.graph = Objects.requireNonNull(graph, "graph");
    navigation.showDetail(targetId);
    scrollTo(0, 0);
    return render();
  }

  void refresh(NetworkGraph graph) {
    this.graph = Objects.requireNonNull(graph, "graph");
    if (navigation.page() == GraphDetailNavigation.Page.DETAIL && !render()) {
      listener.onBack();
    }
  }

  void close() {
    navigation.showDiagram();
    page.removeAllViews();
    setContentDescription("");
  }

  boolean isOpen() {
    return navigation.page() == GraphDetailNavigation.Page.DETAIL;
  }

  private boolean render() {
    page.removeAllViews();
    Optional<GraphDetailPage> found = viewModel.detail(graph, navigation.targetId().orElse(""));
    if (found.isEmpty()) {
      navigation.showDiagram();
      setContentDescription("");
      return false;
    }
    GraphDetailPage detail = found.get();
    setContentDescription(GraphAccessibility.detailDescription(detail));
    TextView back = AppTheme.text(getContext(), "\u2039 Graph", 13f, AppTheme.ACCENT, true);
    back.setContentDescription(getContext().getString(R.string.graph_detail_back_description));
    back.setClickable(true);
    back.setFocusable(true);
    back.setOnClickListener(clicked -> {
      close();
      listener.onBack();
    });
    page.addView(back);
    addHeader(detail);
    for (GraphDetailSection section : detail.sections()) {
      addSection(section);
    }
    if (!detail.links().isEmpty()) {
      LinearLayout linksCard = AppTheme.card(getContext());
      linksCard.addView(
          AppTheme.text(getContext(), detail.linksTitle(), 16f, AppTheme.TEXT_PRIMARY, true));
      for (GraphDetailLink link : detail.links()) {
        LinearLayout row = linkRow(link);
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(clicked -> {
          navigation.showDetail(link.targetId());
          scrollTo(0, 0);
          if (!render()) {
            listener.onBack();
          }
        });
        linksCard.addView(row);
      }
      page.addView(linksCard);
    }
    return true;
  }

  private void addHeader(GraphDetailPage detail) {
    LinearLayout header = new LinearLayout(getContext());
    header.setOrientation(LinearLayout.HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(0, AppTheme.dp(getContext(), 10), 0, AppTheme.dp(getContext(), 8));
    int tone = stateColor(detail.state(), detail.health());
    TextView stateDot = AppTheme.text(getContext(), "\u25CF", 14f, tone, false);
    stateDot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    header.addView(stateDot);
    LinearLayout titleColumn = new LinearLayout(getContext());
    titleColumn.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams titleParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    titleParams.leftMargin = AppTheme.dp(getContext(), 10);
    titleColumn.addView(AppTheme.sectionLabel(getContext(), detail.typeLabel()));
    titleColumn.addView(AppTheme.headline(getContext(), detail.title()));
    titleColumn.addView(AppTheme.body(getContext(), detail.subtitle()));
    header.addView(titleColumn, titleParams);
    header.addView(AppTheme.pill(getContext(), detail.state().wireValue(), tone));
    page.addView(header);
  }

  private void addSection(GraphDetailSection section) {
    LinearLayout card = AppTheme.card(getContext());
    card.addView(AppTheme.text(getContext(), section.title(), 16f, AppTheme.TEXT_PRIMARY, true));
    for (GraphDetailField field : section.fields()) {
      addInfoRow(card, field.label(), field.value());
    }
    page.addView(card);
  }

  private LinearLayout linkRow(GraphDetailLink link) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, AppTheme.dp(getContext(), 8), 0, AppTheme.dp(getContext(), 8));
    LinearLayout column = new LinearLayout(getContext());
    column.setOrientation(LinearLayout.VERTICAL);
    column.addView(AppTheme.sectionLabel(getContext(), link.typeLabel()));
    column.addView(AppTheme.text(getContext(), link.title(), 14f, AppTheme.TEXT_PRIMARY, true));
    column.addView(AppTheme.body(getContext(), link.subtitle()));
    LinearLayout.LayoutParams columnParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    row.addView(column, columnParams);
    row.addView(AppTheme.text(getContext(), "\u203A", 20f, AppTheme.TEXT_MUTED, false));
    row.setContentDescription(GraphAccessibility.linkDescription(link));
    return row;
  }

  private void addInfoRow(LinearLayout card, String label, String value) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, AppTheme.dp(getContext(), 6), 0, AppTheme.dp(getContext(), 6));
    TextView labelView = AppTheme.text(getContext(), label, 12f, AppTheme.TEXT_MUTED, false);
    labelView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    row.addView(labelView);
    TextView valueView = AppTheme.text(getContext(), value, 13f, AppTheme.TEXT_PRIMARY, false);
    valueView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    valueView.setGravity(Gravity.END);
    row.setContentDescription(label + ": " + value);
    LinearLayout.LayoutParams valueParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    valueParams.leftMargin = AppTheme.dp(getContext(), 12);
    row.addView(valueView, valueParams);
    card.addView(row);
  }

  private static int stateColor(GraphState state, EndpointHealth health) {
    if (health == EndpointHealth.UNHEALTHY || state == GraphState.EXPIRED) {
      return AppTheme.RED;
    }
    if (state == GraphState.DISCONNECTED) {
      return AppTheme.AMBER;
    }
    if (health == EndpointHealth.HEALTHY
        || state == GraphState.ACTIVE
        || state == GraphState.CONNECTED) {
      return AppTheme.GREEN;
    }
    return AppTheme.TEXT_MUTED;
  }
}
