package dev.mbanucu.phonerouter;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import java.util.Objects;
import java.util.Optional;

/** Graph screen: block/arrow diagram summary and detail pages for tapped blocks and arrows. */
final class GraphPanel extends LinearLayout {
  private final TextView summaryView;
  private final TextView legendView;
  private final GraphDiagramView diagramView;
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
    summaryView = AppTheme.body(context, "");
    content.addView(summaryView);
    legendView =
        AppTheme.text(
            context,
            context.getString(R.string.graph_legend_hint),
            12f,
            AppTheme.TEXT_MUTED,
            false);
    legendView.setPadding(0, AppTheme.dp(context, 4), 0, AppTheme.dp(context, 12));
    content.addView(legendView);
    diagramView = new GraphDiagramView(context);
    diagramView.setOnTargetTapListener(this::openDetail);
    content.addView(diagramView);
    diagramScroll.addView(content);
    detailPanel = new GraphDetailPanel(context, this::showDiagram);
    detailPanel.setVisibility(View.GONE);
    addView(detailPanel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    refresh(Optional.empty());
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
      summaryView.setText(R.string.graph_stopped_hint);
      return;
    }
    NetworkGraph current = graph.orElseThrow();
    currentGraph = Optional.of(current);
    diagramView.setGraph(current);
    diagramView.setVisibility(View.VISIBLE);
    legendView.setVisibility(View.VISIBLE);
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
