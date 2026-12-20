package dev.mbanucu.phonerouter;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.ui.GraphAccessibility;
import dev.mbanucu.phonerouter.core.ui.GraphAccessibleEntry;
import dev.mbanucu.phonerouter.core.ui.GraphCanvasModel;
import dev.mbanucu.phonerouter.core.ui.GraphCanvasViewModel;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Graph screen: grouped block canvas from shared state, connection-arrow diagram and detail pages
 * for tapped blocks and arrows.
 */
final class GraphPanel extends LinearLayout {
  private final GraphCanvasViewModel viewModel = new GraphCanvasViewModel();
  private final TextView headlineView;
  private final TextView summaryView;
  private final TextView emptyView;
  private final GraphCanvasView canvasView;
  private final TextView legendView;
  private final GraphDiagramView diagramView;
  private final TextView itemsTitle;
  private final LinearLayout itemsCard;
  private final ScrollView diagramScroll;
  private final GraphDetailPanel detailPanel;
  private Optional<NetworkGraph> currentGraph = Optional.empty();

  GraphPanel(Context context) {
    super(context);
    setOrientation(VERTICAL);
    setBackgroundColor(AppTheme.BACKGROUND);
    diagramScroll = new ScrollView(context);
    diagramScroll.setFillViewport(true);
    addView(
        diagramScroll,
        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    LinearLayout content = new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    int paddingX = AppTheme.dp(context, 16);
    content.setPadding(paddingX, AppTheme.dp(context, 4), paddingX, AppTheme.dp(context, 24));
    headlineView = AppTheme.headline(context, "");
    content.addView(headlineView);
    summaryView = AppTheme.body(context, "");
    content.addView(summaryView);
    canvasView = new GraphCanvasView(context);
    LinearLayout.LayoutParams canvasParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    canvasParams.topMargin = AppTheme.dp(context, 10);
    content.addView(canvasView, canvasParams);
    emptyView = AppTheme.body(context, "");
    emptyView.setPadding(0, AppTheme.dp(context, 12), 0, 0);
    content.addView(emptyView);
    legendView =
        AppTheme.text(
            context,
            context.getString(R.string.graph_legend_hint),
            12f,
            AppTheme.TEXT_MUTED,
            false);
    legendView.setPadding(0, AppTheme.dp(context, 12), 0, AppTheme.dp(context, 12));
    content.addView(legendView);
    diagramView = new GraphDiagramView(context);
    diagramView.setOnTargetTapListener(this::openDetail);
    content.addView(diagramView);
    TextView footnote =
        AppTheme.text(
            context,
            "Blocks show the current directory network snapshot. Tap a block or connection to"
                + " open details.",
            11f,
            AppTheme.TEXT_MUTED,
            false);
    footnote.setPadding(0, AppTheme.dp(context, 12), 0, 0);
    content.addView(footnote);
    itemsTitle = AppTheme.sectionLabel(context, context.getString(R.string.graph_items_title));
    itemsTitle.setPadding(0, AppTheme.dp(context, 12), 0, AppTheme.dp(context, 6));
    content.addView(itemsTitle);
    itemsCard = new LinearLayout(context);
    itemsCard.setOrientation(LinearLayout.VERTICAL);
    content.addView(itemsCard);
    diagramScroll.addView(content);
    detailPanel = new GraphDetailPanel(context, this::showDiagram);
    detailPanel.setVisibility(View.GONE);
    addView(detailPanel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    refresh(Optional.empty());
    render(viewModel.view(NetworkGraph.empty()));
  }

  void refresh(AppStateSnapshot snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    render(viewModel.view(snapshot.graph()));
  }

  void refresh(Optional<NetworkGraph> graph) {
    Objects.requireNonNull(graph, "graph");
    if (graph.isEmpty()) {
      currentGraph = Optional.empty();
      detailPanel.close();
      showDiagram();
      diagramView.clear();
      diagramView.setVisibility(View.GONE);
      legendView.setVisibility(View.GONE);
      itemsTitle.setVisibility(View.GONE);
      itemsCard.setVisibility(View.GONE);
      itemsCard.removeAllViews();
      summaryView.setText(R.string.graph_stopped_hint);
      return;
    }
    NetworkGraph current = graph.orElseThrow();
    currentGraph = Optional.of(current);
    diagramView.setGraph(current);
    diagramView.setVisibility(View.VISIBLE);
    legendView.setVisibility(View.VISIBLE);
    renderItems(current);
    int blocks = current.nodes().size();
    int connections = current.connections().size();
    String summary =
        blocks
            + (blocks == 1 ? " block" : " blocks")
            + " \u00b7 "
            + connections
            + (connections == 1 ? " connection" : " connections");
    if (connections == 0) {
      summary += " \u00b7 " + getContext().getString(R.string.graph_empty_hint);
    }
    summaryView.setText(summary);
    if (detailPanel.isOpen()) {
      detailPanel.refresh(current);
      if (detailPanel.isOpen()) {
        showDetail();
      } else {
        showDiagram();
      }
    } else {
      showDiagram();
    }
  }

  private void render(GraphCanvasModel model) {
    headlineView.setText(model.headline());
    summaryView.setText(model.summary());
    emptyView.setText(model.emptyText());
    emptyView.setVisibility(model.empty() ? VISIBLE : GONE);
    canvasView.setVisibility(model.empty() ? GONE : VISIBLE);
    canvasView.setModel(model);
  }

  private void renderItems(NetworkGraph graph) {
    itemsCard.removeAllViews();
    List<GraphAccessibleEntry> entries = GraphAccessibility.entries(graph);
    for (GraphAccessibleEntry entry : entries) {
      itemsCard.addView(itemRow(entry));
    }
    int visibility = entries.isEmpty() ? View.GONE : View.VISIBLE;
    itemsTitle.setVisibility(visibility);
    itemsCard.setVisibility(visibility);
  }

  private View itemRow(GraphAccessibleEntry entry) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(LinearLayout.VERTICAL);
    int padding = AppTheme.dp(getContext(), 12);
    row.setPadding(padding, padding, padding, padding);
    row.setMinimumHeight(AppTheme.dp(getContext(), 48));
    row.setBackground(
        AppTheme.rounded(getContext(), AppTheme.SURFACE, AppTheme.SURFACE_BORDER, 12));
    row.setContentDescription(entry.description());
    row.addView(AppTheme.sectionLabel(getContext(), entry.typeLabel()));
    row.addView(AppTheme.text(getContext(), entry.title(), 14f, AppTheme.TEXT_PRIMARY, true));
    row.addView(AppTheme.body(getContext(), entry.subtitle()));
    row.setClickable(true);
    row.setFocusable(true);
    row.setOnClickListener(clicked -> openDetail(entry.targetId()));
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    params.bottomMargin = AppTheme.dp(getContext(), 8);
    row.setLayoutParams(params);
    return row;
  }

  private void openDetail(String targetId) {
    if (currentGraph.isEmpty()) {
      return;
    }
    if (detailPanel.open(currentGraph.orElseThrow(), targetId)) {
      showDetail();
    } else {
      showDiagram();
    }
  }

  private void showDetail() {
    diagramScroll.setVisibility(View.GONE);
    detailPanel.setVisibility(View.VISIBLE);
  }

  private void showDiagram() {
    detailPanel.setVisibility(View.GONE);
    diagramScroll.setVisibility(View.VISIBLE);
  }
}
